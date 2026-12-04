"""No note persistence. Run ONE worker: budgets and deduplication are process-local."""
import asyncio
import hashlib
import hmac
import json
import logging
import time
from dataclasses import dataclass, field, replace
from datetime import datetime, timezone
from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from .providers import GatewayError, ModelProvider, ProviderConfig
from .schemas import TransformRequest, TransformResponse, validate_result
from .prompts import PROMPT_VERSION
from .config import load_config
from .models import ModelCatalog, models_url
from .agent import AgentRequest, agent_step

log = logging.getLogger("notes_ai")
if not log.handlers:
    handler = logging.StreamHandler()
    handler.setFormatter(logging.Formatter("%(asctime)s %(levelname)s %(message)s"))
    log.addHandler(handler)
log.setLevel(logging.INFO)
log.propagate = False


@dataclass
class Settings:
    token_hashes: dict[str, str] = field(default_factory=dict)
    daily_requests: int = 100
    global_token_budget: int = 200000
    context_tokens: int = 32768
    output_tokens: int = 4096
    request_timeout: float = 24

    @classmethod
    def from_env(cls, config=None):
        config = load_config() if config is None else config
        tokens = json.loads(config.get("AI_ACCESS_TOKEN_HASHES", "") or "{}")
        if not isinstance(tokens, dict) or any(not isinstance(k, str) or not isinstance(v, str)
                or len(v) != 64 or any(c not in "0123456789abcdef" for c in v) for k, v in tokens.items()):
            raise RuntimeError("Invalid access-token configuration")
        personal_token = config.get("AI_GATEWAY_TOKEN", "")
        if personal_token and not tokens:
            if len(personal_token) < 16 or len(personal_token) > 512 or any(c not in
                    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-" for c in personal_token):
                raise RuntimeError("Invalid personal gateway token")
            tokens["local"] = hashlib.sha256(personal_token.encode()).hexdigest()
        settings = cls(token_hashes=tokens,
                       daily_requests=int(config.get("AI_DAILY_REQUESTS", "100")),
                       global_token_budget=int(config.get("AI_GLOBAL_TOKEN_BUDGET", "200000")),
                       context_tokens=int(config.get("AI_CONTEXT_TOKENS", "32768")),
                       output_tokens=int(config.get("AI_OUTPUT_TOKENS", "4096")))
        if min(settings.daily_requests, settings.global_token_budget,
               settings.context_tokens, settings.output_tokens) <= 0:
            raise RuntimeError("AI limits must be positive")
        return settings


def create_app(settings: Settings | None = None, provider=None, catalog=None) -> FastAPI:
    config = load_config() if settings is None or provider is None else {}
    settings = settings or Settings.from_env(config)
    provider = provider or ModelProvider(ProviderConfig(
        config.get("AI_MODEL_URL", "https://api.deepseek.com/chat/completions"),
        config.get("AI_MODEL_API_KEY", ""), config.get("AI_MODEL_NAME", ""),
        settings.context_tokens, settings.output_tokens, config.get("AI_MODEL_THINKING", "")))
    if catalog is None and isinstance(provider, ModelProvider):
        catalog = ModelCatalog(config.get("AI_MODELS_URL", "") or models_url(provider.config.url), provider.config.key)
    app = FastAPI(title="Notes AI Gateway", docs_url=None, redoc_url=None, openapi_url=None)
    # Keys contain subject/request identity and hashes only; completed note results are never cached.
    jobs = {}
    counts = {}
    budget = {"day": datetime.now(timezone.utc).date(), "used": 0, "reserved": 0}

    @app.middleware("http")
    async def bounded_body(request: Request, call_next):
        if request.url.path in ("/v1/notes/transform", "/v1/agent/step"):
            body = bytearray()
            async for chunk in request.stream():
                body.extend(chunk)
                if len(body) > 128 * 1024:
                    return JSONResponse({"code": "INPUT_TOO_LONG"}, status_code=413)
            request._body = bytes(body)
        return await call_next(request)

    @app.exception_handler(RequestValidationError)
    async def validation_error(_request, _error):
        return JSONResponse({"code": "INVALID_REQUEST"}, status_code=422)

    @app.exception_handler(HTTPException)
    async def http_error(_request, error):
        return JSONResponse({"code": error.detail}, status_code=error.status_code)

    @app.get("/health")
    async def health():
        return {"status": "ok", "configured": bool(settings.token_hashes)}

    def authenticate(authorization):
        if not settings.token_hashes:
            raise HTTPException(503, "AUTH_NOT_CONFIGURED")
        if not authorization.startswith("Bearer ") or len(authorization) > 1024:
            raise HTTPException(401, "UNAUTHORIZED")
        digest = hashlib.sha256(authorization[7:].encode()).hexdigest()
        subject = next((key for key, value in settings.token_hashes.items()
                        if hmac.compare_digest(digest, value)), None)
        if subject is None:
            raise HTTPException(401, "UNAUTHORIZED")
        return subject

    @app.get("/v1/models")
    async def list_models(authorization: str = Header(default="")):
        authenticate(authorization)
        if catalog is None:
            raise HTTPException(503, "MODEL_LIST_NOT_CONFIGURED")
        try:
            available = await asyncio.wait_for(catalog.list(), timeout=8)
            default = getattr(getattr(provider, "config", None), "model", "")
            selected = next((model.id for model in available if model.id == default and model.selectable), None)
            selected = selected or next((model.id for model in available if model.selectable), None)
            return {"object": "list", "data": [model.public() for model in available], "default_model": selected}
        except GatewayError as error:
            raise HTTPException(error.status, error.code) from None
        except asyncio.TimeoutError:
            raise HTTPException(504, "MODEL_LIST_TIMEOUT") from None

    @app.post("/v1/notes/transform", response_model=TransformResponse)
    async def transform(request: TransformRequest, authorization: str = Header(default="")):
        subject = authenticate(authorization)
        today = datetime.now(timezone.utc).date()
        if today != budget["day"] and not any(job[1] is not None for job in jobs.values()):
            jobs.clear()
            counts.clear()
            budget.update(day=today, used=0, reserved=0)
        key = (subject, request.request_id)
        fingerprint = hashlib.sha256(request.model_dump_json().encode()).hexdigest()
        if key in jobs:
            previous_hash, task = jobs[key]
            if fingerprint != previous_hash:
                raise HTTPException(409, "REQUEST_ID_CONFLICT")
            if task is None:
                raise HTTPException(409, "REQUEST_FINISHED")
        else:
            if counts.get(subject, 0) >= settings.daily_requests:
                raise HTTPException(429, "DAILY_LIMIT")
            if sum(job[1] is not None for job in jobs.values()) >= 8:
                raise HTTPException(429, "GATEWAY_BUSY")
            # Reserve the entire configured context per call: no concurrent budget oversubscription.
            reserve = 2 * settings.context_tokens
            if budget["used"] + budget["reserved"] + reserve > settings.global_token_budget:
                raise HTTPException(429, "BUDGET_LIMIT")
            counts[subject] = counts.get(subject, 0) + 1
            budget["reserved"] += reserve

            async def execute():
                usage = reserve  # Failed/timeout calls may still be billed; retain conservative charge.
                started = time.monotonic()
                chosen_provider = provider
                try:
                    async def invoke():
                        nonlocal chosen_provider
                        if isinstance(provider, ModelProvider):
                            chosen = await catalog.choose(request.model, provider.config.model)
                            chosen_provider = ModelProvider(replace(provider.config, model=chosen.id,
                                context_tokens=min(provider.config.context_tokens, chosen.context_window or provider.config.context_tokens),
                                output_tokens=min(provider.config.output_tokens, chosen.max_output_tokens or provider.config.output_tokens)))
                        elif request.model is not None and catalog is not None:
                            await catalog.choose(request.model)
                        return await chosen_provider(request)
                    result, usage = await asyncio.wait_for(invoke(), timeout=settings.request_timeout)
                    validate_result(result, request)
                    return TransformResponse(**result.model_dump(), request_id=request.request_id)
                except asyncio.TimeoutError:
                    raise GatewayError("MODEL_TIMEOUT", 504) from None
                except GatewayError as error:
                    if error.usage is not None:
                        usage = error.usage
                    if error.code in {"MODEL_NOT_AVAILABLE", "MODEL_NOT_TEXT", "NO_TEXT_MODELS", "MODEL_LIST_NOT_CONFIGURED",
                                      "MODEL_KEY_REJECTED", "MODEL_LIST_BUSY", "MODEL_LIST_UNAVAILABLE", "INVALID_MODEL_LIST",
                                      "MODEL_LIST_TIMEOUT", "MODEL_NOT_CONFIGURED", "CONTEXT_TOO_LONG"}:
                        usage = 0  # Metadata and local validation failures do not invoke inference.
                    raise
                except Exception:
                    raise GatewayError("INVALID_MODEL_RESULT") from None
                finally:
                    budget["reserved"] -= reserve
                    budget["used"] += max(0, usage)
                    jobs[key] = (fingerprint, None)
                    log.info("request=%s prompt=%s model=%s elapsed_ms=%d tokens=%d", request.request_id,
                             PROMPT_VERSION, getattr(getattr(chosen_provider, "config", None), "model", "test"),
                             int((time.monotonic() - started) * 1000), max(0, usage))

            task = asyncio.create_task(execute())
            # Consume exceptions even when every waiting HTTP request disconnects.
            task.add_done_callback(lambda done: None if done.cancelled() else done.exception())
            jobs[key] = (fingerprint, task)
        try:
            return await asyncio.shield(task)
        except GatewayError as error:
            raise HTTPException(error.status, error.code) from None

    @app.post("/v1/agent/step")
    async def plan_agent(request: AgentRequest, authorization: str = Header(default="")):
        subject = authenticate(authorization)
        today = datetime.now(timezone.utc).date()
        if today != budget["day"] and not any(job[1] is not None for job in jobs.values()):
            jobs.clear()
            counts.clear()
            budget.update(day=today, used=0, reserved=0)
        if not isinstance(provider, ModelProvider) or catalog is None:
            raise HTTPException(503, "AGENT_NOT_CONFIGURED")
        key = (subject, "agent:" + request.request_id)
        fingerprint = hashlib.sha256(request.model_dump_json().encode()).hexdigest()
        if key in jobs:
            old_hash, task = jobs[key]
            if old_hash != fingerprint:
                raise HTTPException(409, "REQUEST_ID_CONFLICT")
            if task is None:
                raise HTTPException(409, "REQUEST_FINISHED")
        else:
            if counts.get(subject, 0) >= settings.daily_requests:
                raise HTTPException(429, "DAILY_LIMIT")
            if sum(job[1] is not None for job in jobs.values()) >= 8:
                raise HTTPException(429, "GATEWAY_BUSY")
            reserve = settings.context_tokens
            if budget["used"] + budget["reserved"] + reserve > settings.global_token_budget:
                raise HTTPException(429, "BUDGET_LIMIT")
            counts[subject] = counts.get(subject, 0) + 1
            budget["reserved"] += reserve
            async def execute_agent():
                usage = reserve
                try:
                    async def invoke():
                        chosen = await catalog.choose(request.model, provider.config.model)
                        return await agent_step(replace(provider.config, model=chosen.id,
                            context_tokens=min(provider.config.context_tokens, chosen.context_window or provider.config.context_tokens),
                            output_tokens=min(provider.config.output_tokens, chosen.max_output_tokens or provider.config.output_tokens)), request)
                    result, usage = await asyncio.wait_for(invoke(), timeout=settings.request_timeout)
                    return result
                except asyncio.TimeoutError:
                    raise GatewayError("MODEL_TIMEOUT", 504) from None
                except GatewayError as error:
                    if error.usage is not None:
                        usage = error.usage
                    if error.code in {"MODEL_NOT_AVAILABLE", "MODEL_NOT_TEXT", "NO_TEXT_MODELS", "MODEL_LIST_NOT_CONFIGURED",
                                      "MODEL_KEY_REJECTED", "MODEL_LIST_BUSY", "MODEL_LIST_UNAVAILABLE", "INVALID_MODEL_LIST",
                                      "MODEL_LIST_TIMEOUT", "MODEL_NOT_CONFIGURED", "CONTEXT_TOO_LONG"}:
                        usage = 0
                    raise
                except Exception:
                    raise GatewayError("INVALID_AGENT_RESULT") from None
                finally:
                    budget["reserved"] -= reserve
                    budget["used"] += max(0, usage)
                    jobs[key] = (fingerprint, None)
                    log.info("agent_request=%s tokens=%d", request.request_id, usage)
            task = asyncio.create_task(execute_agent())
            task.add_done_callback(lambda done: None if done.cancelled() else done.exception())
            jobs[key] = (fingerprint, task)
        try:
            return await asyncio.shield(task)
        except GatewayError as error:
            raise HTTPException(error.status, error.code) from None

    return app


app = create_app()

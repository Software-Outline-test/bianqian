import asyncio
import json
from dataclasses import dataclass
import httpx
from .prompts import messages
from .schemas import ModelResult, TransformRequest, validate_result


class GatewayError(Exception):
    def __init__(self, code: str, status: int = 502, usage: int | None = None):
        self.code, self.status = code, status
        self.usage = usage


@dataclass(frozen=True)
class ProviderConfig:
    url: str
    key: str
    model: str
    context_tokens: int = 32768
    output_tokens: int = 4096
    thinking: str = ""


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate JSON key")
        result[key] = value
    return result


class ModelProvider:
    def __init__(self, config: ProviderConfig):
        self.config = config

    async def __call__(self, request: TransformRequest) -> tuple[ModelResult, int]:
        config = self.config
        if not config.key or not config.model or not config.url.startswith("https://"):
            raise GatewayError("MODEL_NOT_CONFIGURED", 503)
        prompt = messages(request)
        # UTF-8 byte count is a conservative input estimate for the supported text tokenizers.
        reserve = len(json.dumps(prompt, ensure_ascii=False).encode("utf-8")) + config.output_tokens + 512
        if reserve > config.context_tokens:
            raise GatewayError("CONTEXT_TOO_LONG", 422)
        payload = {"model": config.model, "messages": prompt, "stream": False,
                   "response_format": {"type": "json_object"}, "max_tokens": config.output_tokens}
        if config.thinking in ("enabled", "disabled"):
            payload["thinking"] = {"type": config.thinking}
        retry_reserve = 0
        known_usage = None
        try:
            async with httpx.AsyncClient(timeout=httpx.Timeout(20, connect=5), follow_redirects=False) as client:
                for attempt in range(2):
                    async with client.stream("POST", config.url, json=payload,
                            headers={"Authorization": "Bearer " + config.key}) as response:
                        if response.status_code == 429 or response.status_code >= 500:
                            if attempt == 0:
                                retry_reserve = reserve
                                try:
                                    delay = min(2, max(.5, float(response.headers.get("Retry-After", ".5"))))
                                except ValueError:
                                    delay = .5
                                await asyncio.sleep(delay)
                                continue
                            raise GatewayError("MODEL_BUSY", 503)
                        if response.status_code != 200:
                            raise GatewayError("MODEL_UNAVAILABLE", 502)
                        data = bytearray()
                        async for chunk in response.aiter_bytes():
                            data.extend(chunk)
                            if len(data) > 512 * 1024:
                                raise GatewayError("INVALID_MODEL_RESULT")
                        envelope = json.loads(data, object_pairs_hook=unique_object)
                    usage = envelope.get("usage", {}).get("total_tokens", reserve)
                    if type(usage) is not int or usage < 0:
                        usage = reserve
                    known_usage = usage + retry_reserve
                    choice = envelope["choices"][0]
                    if choice["finish_reason"] != "stop" or choice["message"].get("refusal"):
                        raise GatewayError("INCOMPLETE_MODEL_RESULT")
                    content = choice["message"]["content"]
                    try:
                        if not isinstance(content, str) or not content.strip():
                            raise ValueError("empty JSON")
                        result = ModelResult.model_validate(json.loads(content, object_pairs_hook=unique_object))
                        validate_result(result, request)
                        return result, known_usage
                    except (ValueError, TypeError, KeyError):
                        if attempt != 0:
                            raise GatewayError("INVALID_MODEL_RESULT", usage=known_usage) from None
                        # Network retries and format repair share one total retry budget.
                        # Regenerate from the original input, never silently edit or accept bad data.
                        repair = ("Return corrected json from the original source only. All required fields must be present. "
                                  "Tags must use the supplied enum without duplicates. source_quote must be an exact substring, "
                                  "and owner/due_text must occur inside that quote or be null. ")
                        repair += ("body MUST be empty; split explicit independent actions into tasks."
                                   if request.operation == "extract_tasks" else
                                   "tasks MUST be exactly []; any action items go in the plain text body, not task objects.")
                        payload["messages"] = [*prompt, {"role": "user", "content": repair}]
                        repair_size = len(json.dumps(payload["messages"], ensure_ascii=False).encode("utf-8")) + config.output_tokens + 512
                        if repair_size > config.context_tokens:
                            raise GatewayError("INVALID_MODEL_RESULT", usage=known_usage) from None
                        retry_reserve = known_usage
                        continue
        except GatewayError as error:
            if error.usage is None:
                error.usage = known_usage
            raise
        except httpx.TimeoutException:
            raise GatewayError("MODEL_TIMEOUT", 504) from None
        except httpx.HTTPError:
            raise GatewayError("MODEL_UNAVAILABLE") from None
        except (ValueError, KeyError, IndexError, TypeError):
            raise GatewayError("INVALID_MODEL_RESULT", usage=known_usage) from None
        raise GatewayError("MODEL_UNAVAILABLE")

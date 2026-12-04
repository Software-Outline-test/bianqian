import asyncio
import json
from pathlib import Path
import httpx
import pytest
from fastapi.testclient import TestClient
from app.config import load_config
from app.main import Settings, create_app
from app.models import ModelCatalog, models_url
from app.providers import GatewayError, ModelProvider, ProviderConfig
from test_gateway import HEADERS, TOKEN, output, request, settings


def entry(identity="provider-text-a", **extra):
    return {"id": identity, "object": "model", "owned_by": "test", **extra}


def mocked_client(monkeypatch, handler):
    original = httpx.AsyncClient
    monkeypatch.setattr(httpx, "AsyncClient", lambda **kwargs: original(transport=httpx.MockTransport(handler), **kwargs))


def test_env_loading_is_explicit_literal_and_environment_wins(tmp_path):
    path = tmp_path / ".env"
    path.write_text("\ufeffAI_MODEL_API_KEY=synthetic${NOT_EXPANDED}\nAI_MODEL_NAME=local-value\n", encoding="utf-8")
    config = load_config(path, {"AI_MODEL_NAME": "environment-value"})
    assert config["AI_MODEL_API_KEY"] == "synthetic${NOT_EXPANDED}"
    assert config["AI_MODEL_NAME"] == "environment-value"
    assert load_config(tmp_path / "absent", {}) == {}


def test_local_token_is_hashed_and_existing_hash_config_has_priority():
    local = Settings.from_env({"AI_GATEWAY_TOKEN": TOKEN})
    assert TOKEN not in str(local.token_hashes)
    assert len(local.token_hashes["local"]) == 64
    configured = settings().token_hashes
    actual = Settings.from_env({"AI_GATEWAY_TOKEN": TOKEN, "AI_ACCESS_TOKEN_HASHES": json.dumps(configured)})
    assert actual.token_hashes == configured
    with pytest.raises(RuntimeError):
        Settings.from_env({"AI_GATEWAY_TOKEN": "short"})


def test_derive_models_url_preserves_compatible_base_path():
    assert models_url("https://model.test/v1/chat/completions") == "https://model.test/v1/models"
    with pytest.raises(GatewayError):
        models_url("https://model.test/custom-route")


def test_catalog_uses_upstream_identity_metadata_and_cache(monkeypatch):
    calls = []
    def handler(req):
        calls.append(req)
        assert req.method == "GET" and req.headers["Authorization"] == "Bearer synthetic-provider-key"
        return httpx.Response(200, json={"object": "list", "data": [
            entry("future-model-2030", name="Future Text", context_window=12000, max_output_tokens=2048,
                  input_modalities=["text"], output_modalities=["text"]),
            entry("audio-only", input_modalities=["audio"], output_modalities=["text"]),
            entry("legacy-text"),
        ]})
    mocked_client(monkeypatch, handler)
    async def run():
        catalog = ModelCatalog("https://model.test/models", "synthetic-provider-key")
        first, second = await asyncio.gather(catalog.list(), catalog.list())
        assert [m.id for m in first] == ["future-model-2030", "audio-only", "legacy-text"]
        assert first == second and len(calls) == 1
        assert first[0].context_window == 12000 and first[0].name == "Future Text"
        assert first[1].selectable is False and first[2].selectable is True
        assert (await catalog.choose(None)).id == "future-model-2030"
        with pytest.raises(GatewayError) as failure:
            await catalog.choose("audio-only")
        assert failure.value.code == "MODEL_NOT_TEXT"
    asyncio.run(run())


@pytest.mark.parametrize("envelope", [
    {"object": "list", "data": [entry("same"), entry("same")]},
    {"object": "list", "data": [entry("invalid\nidentity")]},
    {"object": "list", "data": [entry(input_modalities="text")]},
    {"object": "list", "data": "bad"},
    {"object": "wrong", "data": []},
])
def test_invalid_catalog_is_sanitized(monkeypatch, envelope):
    mocked_client(monkeypatch, lambda req: httpx.Response(200, json=envelope))
    with pytest.raises(GatewayError) as failure:
        asyncio.run(ModelCatalog("https://model.test/models", "key").list())
    assert failure.value.code == "INVALID_MODEL_LIST"


@pytest.mark.parametrize("status,code", [(401, "MODEL_KEY_REJECTED"), (403, "MODEL_KEY_REJECTED"),
    (429, "MODEL_LIST_BUSY"), (500, "MODEL_LIST_UNAVAILABLE"), (302, "MODEL_LIST_UNAVAILABLE")])
def test_upstream_list_errors_do_not_leak_credentials(monkeypatch, status, code):
    calls = []
    def handler(req):
        calls.append(req)
        return httpx.Response(status, json={"secret": "do-not-expose"}, headers={"Location": "https://untrusted.test"})
    mocked_client(monkeypatch, handler)
    with TestClient(create_app(settings(), ModelProvider(ProviderConfig("https://model.test/chat/completions", "key", "")))) as client:
        response = client.get("/v1/models", headers=HEADERS)
        assert response.status_code in (502, 503)
        assert response.json() == {"code": code}
        assert len(calls) == 1


def test_models_endpoint_requires_auth_and_preserves_empty_list(monkeypatch):
    calls = []
    def handler(req):
        calls.append(req)
        return httpx.Response(200, json={"object": "list", "data": []})
    mocked_client(monkeypatch, handler)
    with TestClient(create_app(settings(), ModelProvider(ProviderConfig("https://model.test/chat/completions", "key", "")))) as client:
        assert client.get("/v1/models").status_code == 401
        assert not calls
        response = client.get("/v1/models", headers=HEADERS)
        assert response.json() == {"object": "list", "data": [], "default_model": None}


def test_selected_model_is_validated_and_used_for_actual_payload(monkeypatch):
    sent = []
    def handler(req):
        if req.method == "GET":
            return httpx.Response(200, json={"object": "list", "data": [entry("text-a"),
                entry("text-b", name="Model B", context_window=16000, max_output_tokens=1024)]})
        sent.append(json.loads(req.content))
        return httpx.Response(200, json={"choices": [{"finish_reason": "stop", "message": {"content": output().model_dump_json()}}],
                                        "usage": {"total_tokens": 100}})
    mocked_client(monkeypatch, handler)
    provider = ModelProvider(ProviderConfig("https://model.test/chat/completions", "key", "", thinking="disabled"))
    with TestClient(create_app(settings(), provider)) as client:
        listed = client.get("/v1/models", headers=HEADERS).json()
        assert listed["default_model"] == "text-a" and listed["data"][1]["name"] == "Model B"
        assert client.post("/v1/notes/transform", headers=HEADERS, json=request(model="not-in-account")).status_code == 422
        assert not sent
        response = client.post("/v1/notes/transform", headers=HEADERS, json=request(model="text-b"))
        assert response.status_code == 200
        assert sent[0]["model"] == "text-b" and sent[0]["max_tokens"] == 1024
        assert sent[0]["thinking"] == {"type": "disabled"}
        response = client.post("/v1/notes/transform", headers=HEADERS, json=request())
        assert response.status_code == 200 and sent[1]["model"] == "text-a"


def test_model_removal_is_detected_after_refresh(monkeypatch):
    identities = ["old-text"]
    def handler(req):
        return httpx.Response(200, json={"object": "list", "data": [entry(i) for i in identities]})
    mocked_client(monkeypatch, handler)
    async def run():
        catalog = ModelCatalog("https://model.test/models", "key", ttl=0)
        assert (await catalog.choose("old-text")).id == "old-text"
        identities[:] = ["new-text"]
        with pytest.raises(GatewayError) as failure:
            await catalog.choose("old-text")
        assert failure.value.code == "MODEL_NOT_AVAILABLE"
        assert (await catalog.choose(None)).id == "new-text"
    asyncio.run(run())

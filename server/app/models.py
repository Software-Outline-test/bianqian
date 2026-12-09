"""Authenticated metadata discovery only; never probes models by running inference."""
from __future__ import annotations

import asyncio
import json
import time
from dataclasses import dataclass
from urllib.parse import urlsplit, urlunsplit
import httpx
from .providers import GatewayError, unique_object
from .schemas import is_model_id


@dataclass(frozen=True)
class AvailableModel:
    id: str
    name: str
    selectable: bool
    context_window: int | None = None
    max_output_tokens: int | None = None

    def public(self):
        return {"id": self.id, "name": self.name, "selectable": self.selectable}


def models_url(chat_url: str) -> str:
    parsed = urlsplit(chat_url)
    suffix = "/chat/completions"
    if not parsed.path.endswith(suffix):
        raise GatewayError("MODEL_LIST_NOT_CONFIGURED", 503)
    return urlunsplit((parsed.scheme, parsed.netloc, parsed.path[:-len(suffix)] + "/models", "", ""))


class ModelCatalog:
    def __init__(self, url: str, key: str, ttl: float = 30):
        self.url, self.key, self.ttl = url, key, ttl
        self._lock = asyncio.Lock()
        self._models: list[AvailableModel] | None = None
        self._expires = 0.0

    async def list(self) -> list[AvailableModel]:
        async with self._lock:
            if self._models is not None and time.monotonic() < self._expires:
                return self._models
            try:
                result = await asyncio.wait_for(self._fetch(), timeout=8)
            except asyncio.TimeoutError:
                raise GatewayError("MODEL_LIST_TIMEOUT", 504) from None
            self._models, self._expires = result, time.monotonic() + self.ttl
            return result

    async def _fetch(self) -> list[AvailableModel]:
        parsed = urlsplit(self.url)
        if not self.key or parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password:
            raise GatewayError("MODEL_LIST_NOT_CONFIGURED", 503)
        try:
            async with httpx.AsyncClient(timeout=httpx.Timeout(6, connect=3), follow_redirects=False) as client:
                async with client.stream("GET", self.url, headers={"Authorization": "Bearer " + self.key}) as response:
                    if response.status_code in (401, 403):
                        raise GatewayError("MODEL_KEY_REJECTED", 503)
                    if response.status_code == 429:
                        raise GatewayError("MODEL_LIST_BUSY", 503)
                    if response.status_code != 200:
                        raise GatewayError("MODEL_LIST_UNAVAILABLE")
                    body = bytearray()
                    async for chunk in response.aiter_bytes():
                        body.extend(chunk)
                        if len(body) > 256 * 1024:
                            raise GatewayError("INVALID_MODEL_LIST")
            envelope = json.loads(body, object_pairs_hook=unique_object)
            entries = envelope["data"]
            if envelope.get("object") != "list" or not isinstance(entries, list) or len(entries) > 256:
                raise ValueError("invalid models envelope")
            result, ids = [], set()
            for entry in entries:
                identity = entry["id"]
                if not is_model_id(identity) or identity in ids:
                    raise ValueError("invalid model ID")
                ids.add(identity)
                name = entry.get("name", identity)
                if not isinstance(name, str) or not name.strip() or len(name) > 200 or any(ord(c) < 32 for c in name):
                    name = identity
                selectable = True
                for key in ("input_modalities", "output_modalities"):
                    modalities = entry.get(key)
                    if modalities is not None:
                        if not isinstance(modalities, list) or any(not isinstance(item, str) for item in modalities):
                            raise ValueError("invalid modalities")
                        selectable = selectable and "text" in modalities
                def limit(key):
                    value = entry.get(key)
                    return value if type(value) is int and value > 0 else None
                result.append(AvailableModel(identity, name, selectable, limit("context_window"), limit("max_output_tokens")))
            return result
        except httpx.TimeoutException:
            raise GatewayError("MODEL_LIST_TIMEOUT", 504) from None
        except httpx.HTTPError:
            raise GatewayError("MODEL_LIST_UNAVAILABLE") from None
        except (KeyError, TypeError, ValueError):
            raise GatewayError("INVALID_MODEL_LIST") from None

    async def choose(self, requested: str | None, default: str = "") -> AvailableModel:
        models = await self.list()
        if requested or default:
            found = next((model for model in models if model.id == (requested or default)), None)
            if found is None:
                raise GatewayError("MODEL_NOT_AVAILABLE", 422)
            if not found.selectable:
                raise GatewayError("MODEL_NOT_TEXT", 422)
            return found
        found = next((model for model in models if model.selectable), None)
        if found is None:
            raise GatewayError("NO_TEXT_MODELS", 503)
        return found

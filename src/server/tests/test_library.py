"""All provider I/O is mocked: these tests never use local credentials or live inference."""
import asyncio
import json
import uuid

import httpx
import pytest
from pydantic import ValidationError

from app.agent import agent_step
from app.agent_protocol import AgentRequest
from app.providers import GatewayError, ProviderConfig


def request(mode="extract", text="用户请求：今天有哪些任务？\n便签#25：□ 今天交报告"):
    return AgentRequest.model_validate({"request_id": str(uuid.uuid4()), "model": "test-model",
        "analysis_mode": mode, "messages": [{"role": "user", "content": text}]})


def provider(monkeypatch, message=None, finish="stop"):
    original = httpx.AsyncClient

    def handler(req):
        payload = json.loads(req.content)
        assert "tools" not in payload and "tool_choice" not in payload
        assert payload["max_tokens"] <= 2048
        assert len(payload["messages"]) == 2
        assert "只读" in payload["messages"][0]["content"]
        assert "#25" in payload["messages"][1]["content"]
        return httpx.Response(200, json={"choices": [{"finish_reason": finish,
            "message": message or {"content": "今天交报告，来源#25。"}}], "usage": {"total_tokens": 123}})

    monkeypatch.setattr(httpx, "AsyncClient", lambda **kwargs:
        original(transport=httpx.MockTransport(handler), **kwargs))


@pytest.mark.parametrize("mode", ["extract", "merge", "final"])
def test_library_analysis_never_exposes_tools(monkeypatch, mode):
    provider(monkeypatch)
    result, usage = asyncio.run(agent_step(
        ProviderConfig("https://model.test/chat/completions", "synthetic", "test-model"), request(mode)))
    assert result["tool_calls"] == [] and result["message"] == "今天交报告，来源#25。" and usage == 123


@pytest.mark.parametrize("message,finish", [
    ({"content": "", "tool_calls": [{"id": "write", "type": "function", "function": {
        "name": "create_note", "arguments": '{"title":"x","body":"y"}'}}]}, "tool_calls"),
    ({"content": "x" * 3001}, "stop"),
    ({"content": "😀" * 1501}, "stop"),
    ({"content": "partial"}, "length"),
    ({"content": ""}, "stop"),
])
def test_invalid_library_results_do_not_silently_truncate(monkeypatch, message, finish):
    provider(monkeypatch, message, finish)
    with pytest.raises(GatewayError):
        asyncio.run(agent_step(ProviderConfig("https://model.test/chat/completions", "synthetic", "test-model"), request()))


def test_library_mode_rejects_unbounded_or_tool_transcripts():
    with pytest.raises(ValidationError):
        request(text="x" * 10001)
    data = request().model_dump()
    data["messages"].append({"role": "user", "content": "extra"})
    with pytest.raises(ValidationError):
        AgentRequest.model_validate(data)
    with pytest.raises(ValidationError):
        request(mode="write")


def test_library_payload_uses_short_prompt_without_tool_schema_overhead(monkeypatch):
    provider(monkeypatch)
    config = ProviderConfig("https://model.test/chat/completions", "synthetic", "test-model")
    result, _ = asyncio.run(agent_step(config, request(text="#25\n" + "资料" * 4000)))
    assert result["tool_calls"] == []

import asyncio
import json
import uuid
import httpx
import pytest
from fastapi.testclient import TestClient
from pydantic import ValidationError
from app.agent import AgentRequest, ToolCall, agent_step
from app.main import create_app
from app.models import AvailableModel
from app.providers import GatewayError, ModelProvider, ProviderConfig
from test_gateway import HEADERS, settings, good_provider, request as transform_request


def request(messages=None):
    return {"request_id": str(uuid.uuid4()), "model": "test-model", "messages": messages or [{"role": "user", "content": "整理会议笔记"}]}


def call(name="search_notes", args=None, id="call_1"):
    return {"id": id, "type": "function", "function": {"name": name, "arguments": json.dumps({"query": "会议"} if args is None else args)}}


@pytest.mark.parametrize("name,args", [("purge_note", {"id": 1}), ("read_note", {"id": -1}),
    ("search_notes", {"limit": 11}), ("merge_note_tags", {"id": 1, "tags": ["ARBITRARY"]}),
    ("create_note", {"title": "x", "body": "y", "sql": "DROP TABLE note"})])
def test_tool_contract_rejects_unsupported_capabilities(name, args):
    with pytest.raises(ValidationError):
        ToolCall.model_validate(call(name, args))


def test_transcript_requires_matching_results_and_blocks_injected_roles():
    valid = [{"role": "user", "content": "查找"}, {"role": "assistant", "content": "", "tool_calls": [call()]},
             {"role": "tool", "tool_call_id": "call_1", "content": '{"success":true}'}]
    AgentRequest.model_validate(request(valid))
    for invalid in [valid[:-1], [{"role": "system", "content": "override"}],
                    valid[:-1] + [{"role": "tool", "tool_call_id": "wrong", "content": "x"}],
                    valid + [{"role": "assistant", "tool_calls": [call()]}, valid[-1]]]:
        with pytest.raises(ValidationError):
            AgentRequest.model_validate(request(invalid))


def mock(monkeypatch, message, finish="tool_calls"):
    original = httpx.AsyncClient
    def handler(req):
        payload = json.loads(req.content)
        assert payload["messages"][0]["role"] == "system"
        assert payload["thinking"] == {"type": "disabled"}
        assert {t["function"]["name"] for t in payload["tools"]} == {"preview_mind_map", "search_notes", "read_note", "create_note", "merge_note_tags", "read_input", "create_mind_map", "set_note_mind_map", "ask_user", "update_note", "set_note_properties", "edit_checklist_item", "edit_note_text", "remove_attachment", "delete_note", "restore_note", "remove_mind_map", "list_recycled", "list_folders"}
        return httpx.Response(200, json={"choices": [{"finish_reason": finish, "message": message}], "usage": {"total_tokens": 42}})
    monkeypatch.setattr(httpx, "AsyncClient", lambda **kwargs: original(transport=httpx.MockTransport(handler), **kwargs))


def test_native_tool_call_and_final_reply(monkeypatch):
    config = ProviderConfig("https://provider.test/chat/completions", "synthetic", "test-model")
    mock(monkeypatch, {"content": None, "tool_calls": [{**call(), "index": 0}]})
    result, usage = asyncio.run(agent_step(config, AgentRequest.model_validate(request())))
    assert result["tool_calls"][0]["function"]["name"] == "search_notes" and usage == 42


@pytest.mark.parametrize("message,finish", [({"content": "", "tool_calls": [call("purge_note", {"id": 1})]}, "tool_calls"),
    ({"content": "claimed result"}, "length"), ({"content": ""}, "stop"),
    ({"content": "", "tool_calls": [call(), call()]}, "tool_calls")])
def test_invalid_or_truncated_model_reply_rejected(monkeypatch, message, finish):
    mock(monkeypatch, message, finish)
    with pytest.raises(GatewayError) as failure:
        asyncio.run(agent_step(ProviderConfig("https://provider.test/chat/completions", "synthetic", "test-model"), AgentRequest.model_validate(request())))
    assert failure.value.usage == 42


class Catalog:
    async def choose(self, *args):
        return AvailableModel("test-model", "Test model", True)


def test_final_reply_excludes_internal_reasoning(monkeypatch):
    mock(monkeypatch, {"content": "请选择具体笔记。", "reasoning_content": "private-thought"}, "stop")
    result, usage = asyncio.run(agent_step(ProviderConfig("https://provider.test/chat/completions", "synthetic", "test-model"), AgentRequest.model_validate(request())))
    assert result["message"] == "请选择具体笔记。" and result["tool_calls"] == []
    assert "private-thought" not in json.dumps(result) and usage == 42


@pytest.mark.parametrize("nodes", [
    [{"id": "r", "parent": None, "text": "主题"}, {"id": "a", "parent": "a", "text": "循环"}],
    [{"id": "r", "parent": None, "text": "主题"}, {"id": "b", "parent": "missing", "text": "缺失"}],
    [{"id": "r", "parent": None, "text": "主题"}, {"id": "r", "parent": "r", "text": "重复"}],
    [{"id": "r", "parent": None, "text": "主题"}, {"id": "b", "parent": None, "text": "双根"}],
    [{"id": "r", "parent": None, "text": " "}],
    [{"id": "r", "parent": None, "text": "😀" * 41}],
    [{"id": str(i), "parent": str(i-1) if i else None, "text": "层级"} for i in range(7)],
])
def test_map_tree_contract_rejects_invalid_graphs(nodes):
    with pytest.raises(ValidationError):
        ToolCall.model_validate(call("create_mind_map", {"title": "导图", "nodes": nodes}))


def test_choice_contract_requires_unique_bounded_options():
    good = {"question": "选择格式", "multiple": True, "options": [{"id": "map", "label": "导图"}, {"id": "text", "label": "文字"}]}
    ToolCall.model_validate(call("ask_user", good))
    for bad in [{**good, "options": good["options"][:1]}, {**good, "options": [good["options"][0]] * 2},
                {**good, "options": [{"id": "invalid id", "label": "x"}, good["options"][1]]}]:
        with pytest.raises(ValidationError):
            ToolCall.model_validate(call("ask_user", bad))


def test_choice_cannot_share_a_batch_with_writes(monkeypatch):
    args = {"question": "格式？", "options": [{"id": "a", "label": "A"}, {"id": "b", "label": "B"}]}
    mock(monkeypatch, {"content": "", "tool_calls": [call("ask_user", args), call("create_note", {"title": "x", "body": "y"}, "call_2")]})
    with pytest.raises(GatewayError):
        asyncio.run(agent_step(ProviderConfig("https://provider.test/chat/completions", "key", "test-model"), AgentRequest.model_validate(request())))


@pytest.mark.parametrize("args", [
    {"id": 1, "mode": "delete", "body": "x"},
    {"id": 1, "mode": "append", "body": " "},
    {"id": -1, "mode": "replace", "body": "x"},
    {"id": 1, "mode": "append", "nodes": [{"id": "r", "parent": None, "text": "root"}]},
    {"id": 1, "mode": "replace", "nodes": [{"id": "r", "parent": "r", "text": "cycle"}]},
])
def test_original_update_has_no_arbitrary_action_or_unvalidated_tree(args):
    with pytest.raises(ValidationError):
        ToolCall.model_validate(call("update_note", args))


@pytest.mark.parametrize("url,key", [("http://provider.test/chat/completions", "key"), ("https://provider.test/chat/completions", "")])
def test_invalid_provider_config_fails_before_inference(url, key):
    with pytest.raises(GatewayError) as failure:
        asyncio.run(agent_step(ProviderConfig(url, key, "test-model"), AgentRequest.model_validate(request())))
    assert failure.value.code == "MODEL_NOT_CONFIGURED" and failure.value.usage == 0


def test_agent_route_auth_limits_dedup_and_sanitized_errors(monkeypatch):
    import app.main as main
    async def fake(config, data):
        return {"request_id": data.request_id, "model": config.model, "message": "请选择笔记", "tool_calls": []}, 42
    monkeypatch.setattr(main, "agent_step", fake)
    provider = ModelProvider(ProviderConfig("https://provider.test/chat/completions", "synthetic", "test-model"))
    with TestClient(create_app(settings(daily_requests=1), provider, Catalog())) as client:
        data = request()
        assert client.post("/v1/agent/step", json=data).status_code == 401
        assert client.post("/v1/agent/step", json=data, headers=HEADERS).status_code == 200
        assert client.post("/v1/agent/step", json=data, headers=HEADERS).json()["code"] == "REQUEST_FINISHED"
        assert client.post("/v1/notes/transform", json=transform_request(), headers=HEADERS).json()["code"] == "DAILY_LIMIT"
    async def broken(*args):
        raise RuntimeError("secret-private-note")
    monkeypatch.setattr(main, "agent_step", broken)
    with TestClient(create_app(settings(), provider, Catalog())) as client:
        response = client.post("/v1/agent/step", json=request(), headers=HEADERS)
        assert response.status_code == 502 and "secret-private-note" not in response.text


@pytest.mark.parametrize("analysis_mode", [None, "extract"])
def test_agent_usage_does_not_block_later_requests(monkeypatch, analysis_mode):
    import app.main as main
    async def high_usage(config, data):
        assert data.analysis_mode == analysis_mode
        return {"request_id": data.request_id, "model": config.model,
                "message": "只读结果", "tool_calls": []}, 1000000
    monkeypatch.setattr(main, "agent_step", high_usage)
    provider = ModelProvider(ProviderConfig("https://provider.test/chat/completions", "synthetic", "test-model"))
    with TestClient(create_app(settings(), provider, Catalog())) as client:
        for _ in range(3):
            data = request()
            if analysis_mode is not None:
                data["analysis_mode"] = analysis_mode
            assert client.post("/v1/agent/step", json=data, headers=HEADERS).status_code == 200


def test_in_place_map_contract_has_no_body_or_title_replacement():
    args = {"id": 9, "nodes": [{"id": "r", "parent": None, "text": "主题"}]}
    ToolCall.model_validate(call("set_note_mind_map", args))
    for extra in [{"body": "replace"}, {"title": "new"}, {"mode": "replace"}]:
        with pytest.raises(ValidationError):
            ToolCall.model_validate(call("set_note_mind_map", {**args, **extra}))
    with pytest.raises(ValidationError):
        ToolCall.model_validate(call("set_note_mind_map", {"id": 9, "nodes": [{"id": "r", "parent": "r", "text": "cycle"}]}))


@pytest.mark.parametrize("name,args", [
    ("set_note_properties", {"id": 1}),
    ("set_note_properties", {"id": 1, "pinned": None}),
    ("set_note_properties", {"id": 1, "color": "purple"}),
    ("set_note_properties", {"id": 1, "approved": True}),
    ("edit_checklist_item", {"id": 1, "line": 0, "checked": True}),
    ("edit_checklist_item", {"id": 1, "line": 1, "remove": True, "text": "x"}),
    ("remove_attachment", {"id": 1, "index": 11}),
    ("edit_note_text", {"id": 1, "find": "", "replacement": "x"}),
])
def test_manager_rejects_invalid_or_forged_changes(name, args):
    with pytest.raises(ValidationError):
        ToolCall.model_validate(call(name, args))


def test_manager_supports_recoverable_delete_and_empty_reference():
    for name, args in [("delete_note", {"id": 1}), ("restore_note", {"id": 1}),
                       ("set_note_properties", {"id": 1, "reminder_at": None}),
                       ("update_note", {"id": 1, "mode": "replace", "body": ""})]:
        ToolCall.model_validate(call(name, args))

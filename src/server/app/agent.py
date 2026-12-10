"""Bounded provider request and response validation for the note assistant."""
import json
import httpx
from .providers import GatewayError, ProviderConfig, unique_object
from .agent_protocol import AgentRequest, ToolCall, TOOLS
from .agent_prompt import SYSTEM
from .library_prompt import PROMPTS as LIBRARY_PROMPTS


async def agent_step(config: ProviderConfig, request: AgentRequest):
    if not config.key or not config.model or not config.url.startswith("https://"):
        raise GatewayError("MODEL_NOT_CONFIGURED", 503, usage=0)
    library = request.analysis_mode is not None
    system = LIBRARY_PROMPTS[request.analysis_mode] if library else SYSTEM
    transcript = [{"role": "system", "content": system}, *[m.model_dump(exclude_none=True) for m in request.messages]]
    output_tokens = min(config.output_tokens, 2048 if library else 4096)
    payload = {"model": config.model, "messages": transcript,
               "thinking": {"type": "disabled"}, "max_tokens": output_tokens, "stream": False}
    if not library:
        payload.update(tools=TOOLS, tool_choice="auto")
    if len(json.dumps(payload, ensure_ascii=False).encode()) + output_tokens + 512 > config.context_tokens:
        raise GatewayError("CONTEXT_TOO_LONG", 422, usage=0)
    usage = None
    try:
        async with httpx.AsyncClient(timeout=httpx.Timeout(20, connect=5), follow_redirects=False) as client:
            async with client.stream("POST", config.url, headers={"Authorization": "Bearer " + config.key}, json=payload) as response:
                if response.status_code != 200:
                    raise GatewayError("AGENT_MODEL_UNAVAILABLE", 503)
                raw = bytearray()
                async for chunk in response.aiter_bytes():
                    raw.extend(chunk)
                    if len(raw) > 256 * 1024:
                        raise GatewayError("INVALID_AGENT_RESULT")
        envelope = json.loads(raw, object_pairs_hook=unique_object)
        reported = envelope.get("usage", {}).get("total_tokens")
        usage = reported if type(reported) is int and reported >= 0 else config.context_tokens
        choice = envelope["choices"][0]
        if choice["finish_reason"] not in ("stop", "tool_calls") or choice["message"].get("refusal"):
            raise GatewayError("INCOMPLETE_AGENT_RESULT", usage=usage)
        message = choice["message"]
        if library and message.get("tool_calls"):
            raise ValueError("read-only analysis cannot call tools")
        calls = []
        for raw_call in message.get("tool_calls", []):
            # DeepSeek may include the transport-only index even in a non-streamed reply.
            raw_call = dict(raw_call)
            index = raw_call.pop("index", None)
            if index is not None and (type(index) is not int or not 0 <= index <= 2):
                raise ValueError("invalid tool index")
            calls.append(ToolCall.model_validate(raw_call))
        if len(calls) > 3 or len({call.id for call in calls}) != len(calls):
            raise ValueError("too many calls")
        review_tools={"ask_user","update_note","set_note_properties","edit_checklist_item","edit_note_text","remove_attachment","delete_note","restore_note","remove_mind_map"}
        if any(call.function.name in review_tools for call in calls) and len(calls) != 1:
            raise ValueError("choice must pause alone")
        content = message.get("content") or ""
        content_limit = 3000 if library else 12000
        if (not isinstance(content, str)
                or (len(content.encode("utf-16-le")) // 2 if library else len(content)) > content_limit
                or (not calls and not content.strip())):
            raise ValueError("empty agent response")
        return {"request_id": request.request_id, "model": config.model,
                "message": content, "tool_calls": [call.model_dump() for call in calls]}, usage
    except httpx.TimeoutException:
        raise GatewayError("MODEL_TIMEOUT", 504, usage=usage) from None
    except httpx.HTTPError:
        raise GatewayError("AGENT_MODEL_UNAVAILABLE", 503, usage=usage) from None
    except (ValueError, KeyError, IndexError, TypeError):
        raise GatewayError("INVALID_AGENT_RESULT", usage=usage) from None

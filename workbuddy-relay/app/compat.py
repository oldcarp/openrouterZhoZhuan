from __future__ import annotations

import hashlib
import json
import uuid
from datetime import UTC, datetime
from typing import Any

# --------------------------------------------------------------------------- helpers


def _uid() -> str:
    return uuid.uuid4().hex


def _now_epoch() -> int:
    return int(datetime.now(UTC).timestamp())


def _iso_now() -> str:
    return datetime.now(UTC).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def dumps(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def text_or(node: Any, fallback: str) -> str:
    if isinstance(node, str) and node.strip():
        return node
    return fallback


def int_or_none(node: Any) -> int | None:
    if isinstance(node, bool):
        return None
    if isinstance(node, (int, float)):
        return int(node)
    return None


def double_or_none(node: Any) -> float | None:
    if isinstance(node, bool):
        return None
    if isinstance(node, (int, float)):
        return float(node)
    return None


def int_value(value: Any) -> int:
    if isinstance(value, bool) or value is None:
        return 0
    try:
        return max(0, int(value))
    except (TypeError, ValueError):
        return 0


def parse_object(value: Any) -> dict[str, Any]:
    if isinstance(value, dict):
        return value
    if isinstance(value, str):
        try:
            node = json.loads(value if value.strip() else "{}")
            return node if isinstance(node, dict) else {}
        except ValueError:
            return {}
    return {}


def parameters(node: Any) -> dict[str, Any]:
    return node if isinstance(node, dict) else {"type": "object", "properties": {}}


def append_text(current: str, text: Any) -> str:
    if not isinstance(text, str) or not text.strip():
        return current
    return f"{current}\n{text}" if current else text


def sse_event(name: str, data: dict[str, Any]) -> str:
    return f"event: {name}\ndata: {dumps(data)}\n\n"


def resolve_model(models_service: Any, settings: Any, requested: Any) -> str:
    """对应旧 ProtocolChatBridge.resolveModel：models/ 前缀剥离、未知模型按配置回落 auto。"""
    if (
        not isinstance(requested, str)
        or not requested.strip()
        or requested.strip().lower() == "auto"
    ):
        return "auto"
    normalized = requested.strip()
    if normalized.startswith("models/"):
        normalized = normalized[len("models/") :]
    model = models_service.find(normalized)
    if model and model.get("enabled") and model.get("china_available"):
        return normalized
    if settings.relay_compat_auto_route_unknown_models:
        return "auto"
    return normalized


# ------------------------------------------------------------- chat response accessors


def response_text(response: dict[str, Any] | None) -> str:
    if not isinstance(response, dict):
        return ""
    choices = response.get("choices")
    if not isinstance(choices, list) or not choices or not isinstance(choices[0], dict):
        return ""
    message = choices[0].get("message")
    if not isinstance(message, dict):
        return ""
    content = message.get("content")
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        return "".join(
            str(part.get("text") or "")
            for part in content
            if isinstance(part, dict) and part.get("type") == "text"
        )
    return ""


def response_tool_calls(response: dict[str, Any] | None) -> list[dict[str, str]]:
    if not isinstance(response, dict):
        return []
    choices = response.get("choices")
    if not isinstance(choices, list) or not choices or not isinstance(choices[0], dict):
        return []
    message = choices[0].get("message")
    if not isinstance(message, dict):
        return []
    raw = message.get("tool_calls")
    if not isinstance(raw, list):
        return []
    result: list[dict[str, str]] = []
    for item in raw:
        if not isinstance(item, dict):
            continue
        function = item.get("function") if isinstance(item.get("function"), dict) else {}
        arguments = function.get("arguments")
        if not isinstance(arguments, str):
            arguments = dumps(arguments) if arguments is not None else "{}"
        result.append(
            {
                "id": str(item.get("id") or f"call_{_uid()}"),
                "name": str(function.get("name") or ""),
                "arguments": arguments,
            }
        )
    return result


def response_usage(response: dict[str, Any] | None) -> tuple[int, int, int]:
    usage = response.get("usage") if isinstance(response, dict) else None
    if not isinstance(usage, dict):
        return 0, 0, 0
    prompt = int_value(usage.get("prompt_tokens"))
    completion = int_value(usage.get("completion_tokens"))
    total = int_value(usage.get("total_tokens"))
    return prompt, completion, total


def response_model(response: dict[str, Any] | None, fallback: str) -> str:
    if isinstance(response, dict):
        relay = response.get("x_relay")
        if isinstance(relay, dict) and relay.get("model_used"):
            return str(relay["model_used"])
        if response.get("model"):
            return str(response["model"])
    return fallback if isinstance(fallback, str) and fallback.strip() else "auto"


def response_finish(response: dict[str, Any] | None) -> str:
    if not isinstance(response, dict):
        return "stop"
    choices = response.get("choices")
    if not isinstance(choices, list) or not choices or not isinstance(choices[0], dict):
        return "stop"
    reason = choices[0].get("finish_reason")
    return str(reason) if reason else "stop"


def response_session_id(response: dict[str, Any] | None) -> str:
    if isinstance(response, dict):
        relay = response.get("x_relay")
        if isinstance(relay, dict) and isinstance(relay.get("session_id"), str):
            return str(relay["session_id"])
    return ""


def response_relay(response: dict[str, Any] | None) -> dict[str, Any]:
    if isinstance(response, dict) and isinstance(response.get("x_relay"), dict):
        return response["x_relay"]
    return {}


# ------------------------------------------------------------------ OpenAI Responses


def _text_from_content(content: Any) -> str:
    if content is None:
        return ""
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        parts: list[str] = []
        for item in content:
            if isinstance(item, str):
                parts.append(item)
            elif isinstance(item, dict):
                text = item.get("text")
                if isinstance(text, str) and text.strip():
                    parts.append(text)
        return "\n".join(parts)
    if isinstance(content, dict):
        text = content.get("text")
        return text if isinstance(text, str) else dumps(content)
    return str(content)


def _append_responses_item(messages: list[dict[str, Any]], item: dict[str, Any]) -> None:
    item_type = str(item.get("type") or "")
    if item_type == "function_call":
        call_id = item.get("call_id")
        call = {
            "id": call_id if isinstance(call_id, str) and call_id else f"call_{uuid.uuid4()}",
            "type": "function",
            "function": {
                "name": str(item.get("name") or ""),
                "arguments": str(item.get("arguments") or "{}"),
            },
        }
        messages.append({"role": "assistant", "content": "", "tool_calls": [call]})
        return
    if item_type == "function_call_output":
        messages.append(
            {
                "role": "tool",
                "tool_call_id": str(item.get("call_id") or ""),
                "content": _text_from_content(item.get("output")),
            }
        )
        return
    role = str(item.get("role") or "user")
    if role.lower() == "developer":
        role = "system"
    messages.append({"role": role, "content": _text_from_content(item.get("content"))})


def _responses_tools(tools: Any) -> list[dict[str, Any]] | None:
    if not isinstance(tools, list) or not tools:
        return None
    result: list[dict[str, Any]] = []
    for node in tools:
        if not isinstance(node, dict):
            continue
        function = node["function"] if isinstance(node.get("function"), dict) else node
        name = function.get("name")
        if not isinstance(name, str) or not name.strip():
            continue
        description = function.get("description")
        result.append(
            {
                "type": "function",
                "function": {
                    "name": name,
                    "description": description if isinstance(description, str) else "",
                    "parameters": parameters(function.get("parameters")),
                },
            }
        )
    return result or None


def _compat_session_id(body: dict[str, Any]) -> str:
    direct = text_or(body.get("session_id"), "")
    if direct:
        return direct
    metadata = body.get("metadata") if isinstance(body.get("metadata"), dict) else {}
    meta_session = text_or(metadata.get("session_id"), "")
    if meta_session:
        return meta_session
    previous = text_or(body.get("previous_response_id"), "")
    if previous.startswith("resp_") and len(previous) > 5:
        return previous[5:]
    return ""


def responses_chat_args(body: dict[str, Any], deployment: str | None) -> dict[str, Any]:
    model = text_or(body.get("model"), deployment if deployment is not None else "auto")
    messages: list[dict[str, Any]] = []
    instructions = body.get("instructions")
    if isinstance(instructions, str) and instructions.strip():
        messages.append({"role": "system", "content": instructions})
    source = body.get("input")
    if isinstance(source, str):
        messages.append({"role": "user", "content": source})
    elif isinstance(source, list):
        for item in source:
            if isinstance(item, str):
                messages.append({"role": "user", "content": item})
            elif isinstance(item, dict):
                _append_responses_item(messages, item)
    if not messages:
        messages.append({"role": "user", "content": ""})
    return {
        "model": model,
        "messages": messages,
        "session_id": _compat_session_id(body),
        "max_tokens": int_or_none(body.get("max_output_tokens")),
        "temperature": double_or_none(body.get("temperature")),
        "tools": _responses_tools(body.get("tools")),
    }


def responses_object(response: dict[str, Any] | None, requested_model: str) -> dict[str, Any]:
    relay_session = response_session_id(response)
    response_id = f"resp_{relay_session}" if relay_session else f"resp_{_uid()}"
    used_model = response_model(response, requested_model)
    text = response_text(response)
    calls = response_tool_calls(response)
    output: list[dict[str, Any]] = []
    if text.strip() or not calls:
        output.append(
            {
                "id": f"msg_{_uid()}",
                "type": "message",
                "status": "completed",
                "role": "assistant",
                "content": [{"type": "output_text", "text": text, "annotations": []}],
            }
        )
    for call in calls:
        output.append(
            {
                "id": f"fc_{_uid()}",
                "type": "function_call",
                "status": "completed",
                "call_id": call["id"],
                "name": call["name"],
                "arguments": call["arguments"],
            }
        )
    prompt, completion, total = response_usage(response)
    return {
        "id": response_id,
        "object": "response",
        "created_at": _now_epoch(),
        "status": "completed",
        "model": used_model,
        "output": output,
        "output_text": text,
        "usage": {
            "input_tokens": prompt,
            "output_tokens": completion,
            "total_tokens": total,
            "input_tokens_details": {"cached_tokens": 0},
            "output_tokens_details": {"reasoning_tokens": 0},
        },
        "x_relay": response_relay(response),
    }


def responses_events(response: dict[str, Any] | None, completed: dict[str, Any]) -> str:
    events: list[str] = []
    in_progress = dict(completed)
    in_progress["status"] = "in_progress"
    in_progress["output"] = []
    events.append(
        sse_event("response.created", {"type": "response.created", "response": in_progress})
    )
    events.append(
        sse_event("response.in_progress", {"type": "response.in_progress", "response": in_progress})
    )
    index = 0
    text = response_text(response)
    calls = response_tool_calls(response)
    if text.strip() or not calls:
        message_id = f"msg_{_uid()}"
        events.append(
            sse_event(
                "response.output_item.added",
                {
                    "type": "response.output_item.added",
                    "output_index": index,
                    "item": {
                        "id": message_id,
                        "type": "message",
                        "status": "in_progress",
                        "role": "assistant",
                        "content": [],
                    },
                },
            )
        )
        events.append(
            sse_event(
                "response.content_part.added",
                {
                    "type": "response.content_part.added",
                    "item_id": message_id,
                    "output_index": index,
                    "content_index": 0,
                    "part": {"type": "output_text", "text": "", "annotations": []},
                },
            )
        )
        events.append(
            sse_event(
                "response.output_text.delta",
                {
                    "type": "response.output_text.delta",
                    "item_id": message_id,
                    "output_index": index,
                    "content_index": 0,
                    "delta": text,
                },
            )
        )
        events.append(
            sse_event(
                "response.output_text.done",
                {
                    "type": "response.output_text.done",
                    "item_id": message_id,
                    "output_index": index,
                    "content_index": 0,
                    "text": text,
                },
            )
        )
        events.append(
            sse_event(
                "response.content_part.done",
                {
                    "type": "response.content_part.done",
                    "item_id": message_id,
                    "output_index": index,
                    "content_index": 0,
                    "part": {"type": "output_text", "text": text, "annotations": []},
                },
            )
        )
        done_item = {
            "id": message_id,
            "type": "message",
            "status": "completed",
            "role": "assistant",
            "content": [{"type": "output_text", "text": text, "annotations": []}],
        }
        events.append(
            sse_event(
                "response.output_item.done",
                {"type": "response.output_item.done", "output_index": index, "item": done_item},
            )
        )
        index += 1
    for call in calls:
        item_id = f"fc_{_uid()}"
        item = {
            "id": item_id,
            "type": "function_call",
            "status": "in_progress",
            "call_id": call["id"],
            "name": call["name"],
            "arguments": "",
        }
        events.append(
            sse_event(
                "response.output_item.added",
                {"type": "response.output_item.added", "output_index": index, "item": item},
            )
        )
        events.append(
            sse_event(
                "response.function_call_arguments.delta",
                {
                    "type": "response.function_call_arguments.delta",
                    "item_id": item_id,
                    "output_index": index,
                    "delta": call["arguments"],
                },
            )
        )
        events.append(
            sse_event(
                "response.function_call_arguments.done",
                {
                    "type": "response.function_call_arguments.done",
                    "item_id": item_id,
                    "output_index": index,
                    "arguments": call["arguments"],
                },
            )
        )
        done_call = dict(item)
        done_call["status"] = "completed"
        done_call["arguments"] = call["arguments"]
        events.append(
            sse_event(
                "response.output_item.done",
                {"type": "response.output_item.done", "output_index": index, "item": done_call},
            )
        )
        index += 1
    events.append(
        sse_event("response.completed", {"type": "response.completed", "response": completed})
    )
    return "".join(events)


# ---------------------------------------------------------------- OpenAI Legacy / Azure


def _prompt_text(prompt: Any) -> str:
    if isinstance(prompt, str):
        return prompt
    if isinstance(prompt, list):
        return "\n".join(item if isinstance(item, str) else dumps(item) for item in prompt)
    if prompt is None:
        return ""
    return dumps(prompt)


def completions_chat_args(body: dict[str, Any], deployment: str | None) -> dict[str, Any]:
    model = text_or(body.get("model"), deployment if deployment is not None else "auto")
    max_tokens = int_or_none(body.get("max_tokens"))
    if max_tokens is None:
        max_tokens = int_or_none(body.get("max_completion_tokens"))
    return {
        "model": model,
        "messages": [{"role": "user", "content": _prompt_text(body.get("prompt"))}],
        "session_id": _compat_session_id(body),
        "max_tokens": max_tokens,
        "temperature": double_or_none(body.get("temperature")),
        "tools": None,
    }


def _completion_choice(response: dict[str, Any] | None) -> dict[str, Any]:
    return {
        "text": response_text(response),
        "index": 0,
        "logprobs": {},
        "finish_reason": response_finish(response),
    }


def completion_object(response: dict[str, Any] | None, requested_model: str) -> dict[str, Any]:
    prompt, completion, total = response_usage(response)
    return {
        "id": f"cmpl-{_uid()}",
        "object": "text_completion",
        "created": _now_epoch(),
        "model": response_model(response, requested_model),
        "choices": [_completion_choice(response)],
        "usage": {
            "prompt_tokens": prompt,
            "completion_tokens": completion,
            "total_tokens": total,
        },
        "x_relay": response_relay(response),
    }


def legacy_stream_body(response: dict[str, Any] | None, requested_model: str) -> str:
    completion = completion_object(response, requested_model)
    chunk = {k: v for k, v in completion.items() if k not in ("usage", "created", "object")}
    chunk["object"] = "text_completion"
    chunk["choices"] = [
        {
            "text": response_text(response),
            "index": 0,
            "logprobs": {},
            "finish_reason": response_finish(response),
        }
    ]
    return f"data: {dumps(chunk)}\n\ndata: [DONE]\n\n"


# --------------------------------------------------------------------- Anthropic Messages


def _block_text(content: Any) -> str:
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        values: list[str] = []
        for item in content:
            if isinstance(item, str):
                values.append(item)
            elif isinstance(item, dict) and isinstance(item.get("text"), str):
                values.append(item["text"])
        return "\n".join(values)
    return ""


def _anthropic_image_part(block: dict[str, Any]) -> dict[str, Any] | None:
    source = block.get("source") if isinstance(block.get("source"), dict) else {}
    source_type = str(source.get("type") or "base64")
    if source_type == "url":
        url = source.get("url")
        if not isinstance(url, str) or not url.strip():
            return None
        return {"type": "image_url", "image_url": {"url": url}}
    media_type = str(source.get("media_type") or "image/png")
    data = source.get("data")
    if not isinstance(data, str) or not data.strip():
        return None
    return {"type": "image_url", "image_url": {"url": f"data:{media_type};base64,{data}"}}


def _append_anthropic_message(messages: list[dict[str, Any]], item: dict[str, Any]) -> None:
    role = str(item.get("role") or "user")
    role = "assistant" if role.lower() == "assistant" else "user"
    content = item.get("content")
    if isinstance(content, str):
        messages.append({"role": role, "content": content})
        return
    text = ""
    parts: list[dict[str, Any]] = []
    tool_calls: list[dict[str, Any]] = []
    tool_results: list[dict[str, Any]] = []
    if isinstance(content, list):
        for block in content:
            if not isinstance(block, dict):
                continue
            block_type = str(block.get("type") or "")
            if block_type == "text":
                text = append_text(text, block.get("text"))
            elif block_type == "image":
                part = _anthropic_image_part(block)
                if part is not None:
                    parts.append(part)
            elif block_type == "tool_use":
                tool_calls.append(
                    {
                        "id": str(block.get("id") or f"toolu_{uuid.uuid4()}"),
                        "type": "function",
                        "function": {
                            "name": str(block.get("name") or ""),
                            "arguments": dumps(block.get("input") if "input" in block else {}),
                        },
                    }
                )
            elif block_type == "tool_result":
                tool_results.append(
                    {
                        "role": "tool",
                        "tool_call_id": str(block.get("tool_use_id") or ""),
                        "content": _block_text(block.get("content")),
                    }
                )
            elif isinstance(block.get("text"), str):
                text = append_text(text, block.get("text"))
    if text.strip() or parts or (role == "assistant" and tool_calls):
        message: dict[str, Any] = {"role": role, "content": text}
        if parts:
            combined: list[dict[str, Any]] = []
            if text.strip():
                combined.append({"type": "text", "text": text})
            combined.extend(parts)
            message["content"] = combined
        if tool_calls:
            message["tool_calls"] = tool_calls
        messages.append(message)
    messages.extend(tool_results)


def _anthropic_tools(tools: Any) -> list[dict[str, Any]] | None:
    if not isinstance(tools, list) or not tools:
        return None
    result: list[dict[str, Any]] = []
    for node in tools:
        if not isinstance(node, dict):
            continue
        name = node.get("name")
        if not isinstance(name, str) or not name.strip():
            continue
        description = node.get("description")
        result.append(
            {
                "type": "function",
                "function": {
                    "name": name,
                    "description": description if isinstance(description, str) else "",
                    "parameters": parameters(node.get("input_schema")),
                },
            }
        )
    return result or None


def anthropic_chat_args(body: dict[str, Any]) -> dict[str, Any]:
    model = text_or(body.get("model"), "auto")
    messages: list[dict[str, Any]] = []
    system = _block_text(body.get("system"))
    if system.strip():
        messages.append({"role": "system", "content": system})
    source = body.get("messages")
    if not isinstance(source, list) or not source:
        raise ValueError("messages 不能为空")
    for item in source:
        if isinstance(item, dict):
            _append_anthropic_message(messages, item)
    metadata = body.get("metadata") if isinstance(body.get("metadata"), dict) else {}
    session_id = text_or(metadata.get("session_id"), "")
    if not session_id:
        session_id = text_or(metadata.get("user_id"), "")
    return {
        "model": model,
        "messages": messages,
        "session_id": session_id,
        "max_tokens": int_or_none(body.get("max_tokens")),
        "temperature": double_or_none(body.get("temperature")),
        "tools": _anthropic_tools(body.get("tools")),
    }


def _anthropic_stop_reason(finish_reason: str) -> str:
    lowered = finish_reason.lower()
    if lowered == "length":
        return "max_tokens"
    if lowered in ("tool_calls", "function_call"):
        return "tool_use"
    return "end_turn"


def anthropic_message_object(
    response: dict[str, Any] | None, requested_model: str
) -> dict[str, Any]:
    model = response_model(response, requested_model)
    text = response_text(response)
    calls = response_tool_calls(response)
    content: list[dict[str, Any]] = []
    if text.strip() or not calls:
        content.append({"type": "text", "text": text})
    for call in calls:
        content.append(
            {
                "type": "tool_use",
                "id": call["id"],
                "name": call["name"],
                "input": parse_object(call["arguments"]),
            }
        )
    prompt, completion, _ = response_usage(response)
    return {
        "id": f"msg_{_uid()}",
        "type": "message",
        "role": "assistant",
        "model": model,
        "content": content,
        "stop_reason": "tool_use" if calls else _anthropic_stop_reason(response_finish(response)),
        "stop_sequence": None,
        "usage": {"input_tokens": prompt, "output_tokens": completion},
        "x_relay": response_relay(response),
    }


def anthropic_message_events(response: dict[str, Any] | None, requested_model: str) -> str:
    model = response_model(response, requested_model)
    text = response_text(response)
    calls = response_tool_calls(response)
    prompt, completion, _ = response_usage(response)
    message_id = f"msg_{_uid()}"
    events = [
        sse_event(
            "message_start",
            {
                "type": "message_start",
                "message": {
                    "id": message_id,
                    "type": "message",
                    "role": "assistant",
                    "model": model,
                    "content": [],
                    "stop_reason": None,
                    "stop_sequence": None,
                    "usage": {"input_tokens": prompt, "output_tokens": 0},
                },
            },
        )
    ]
    index = 0
    if text.strip() or not calls:
        events.append(
            sse_event(
                "content_block_start",
                {
                    "type": "content_block_start",
                    "index": index,
                    "content_block": {"type": "text", "text": ""},
                },
            )
        )
        events.append(
            sse_event(
                "content_block_delta",
                {
                    "type": "content_block_delta",
                    "index": index,
                    "delta": {"type": "text_delta", "text": text},
                },
            )
        )
        events.append(
            sse_event("content_block_stop", {"type": "content_block_stop", "index": index})
        )
        index += 1
    for call in calls:
        events.append(
            sse_event(
                "content_block_start",
                {
                    "type": "content_block_start",
                    "index": index,
                    "content_block": {
                        "type": "tool_use",
                        "id": call["id"],
                        "name": call["name"],
                        "input": {},
                    },
                },
            )
        )
        events.append(
            sse_event(
                "content_block_delta",
                {
                    "type": "content_block_delta",
                    "index": index,
                    "delta": {"type": "input_json_delta", "partial_json": call["arguments"]},
                },
            )
        )
        events.append(
            sse_event("content_block_stop", {"type": "content_block_stop", "index": index})
        )
        index += 1
    events.append(
        sse_event(
            "message_delta",
            {
                "type": "message_delta",
                "delta": {
                    "stop_reason": (
                        "tool_use" if calls else _anthropic_stop_reason(response_finish(response))
                    ),
                    "stop_sequence": "",
                },
                "usage": {"output_tokens": completion},
            },
        )
    )
    events.append(sse_event("message_stop", {"type": "message_stop"}))
    return "".join(events)


# ------------------------------------------------------------------------- Gemini v1beta


def gemini_models_payload(models: list[dict[str, Any]]) -> dict[str, Any]:
    items: list[dict[str, Any]] = []
    for model in models:
        model_id = str(model.get("id") or "")
        item = {
            "name": f"models/{model_id}",
            "displayName": str(model.get("name") or model_id),
            "description": str(model.get("description") or ""),
            "inputTokenLimit": int_value(model.get("context_length")),
            "outputTokenLimit": 8192,
            "supportedGenerationMethods": ["generateContent", "streamGenerateContent"],
        }
        items.append(item)
    return {"models": items}


def _gemini_text(parts: Any) -> str:
    if not isinstance(parts, list):
        return ""
    text = ""
    for part in parts:
        if isinstance(part, dict) and isinstance(part.get("text"), str):
            text = append_text(text, part["text"])
    return text


def _append_gemini_content(messages: list[dict[str, Any]], content: dict[str, Any]) -> None:
    role = str(content.get("role") or "user")
    role = "assistant" if role.lower() in ("model", "assistant") else "user"
    text = ""
    parts: list[dict[str, Any]] = []
    tool_calls: list[dict[str, Any]] = []
    tool_responses: list[dict[str, Any]] = []
    source_parts = content.get("parts")
    if isinstance(source_parts, list):
        for part in source_parts:
            if not isinstance(part, dict):
                continue
            if isinstance(part.get("text"), str):
                text = append_text(text, part["text"])
            inline = part["inlineData"] if "inlineData" in part else part.get("inline_data")
            if isinstance(inline, dict):
                mime = inline.get("mimeType") or inline.get("mime_type") or "image/png"
                data = inline.get("data")
                if isinstance(data, str) and data.strip():
                    parts.append(
                        {
                            "type": "image_url",
                            "image_url": {"url": f"data:{mime};base64,{data}"},
                        }
                    )
            function_call = (
                part["functionCall"] if "functionCall" in part else part.get("function_call")
            )
            if isinstance(function_call, dict):
                args = function_call.get("args")
                tool_calls.append(
                    {
                        "id": f"call_{_uid()}",
                        "type": "function",
                        "function": {
                            "name": str(function_call.get("name") or ""),
                            "arguments": dumps(args if args is not None else {}),
                        },
                    }
                )
            function_response = (
                part["functionResponse"]
                if "functionResponse" in part
                else part.get("function_response")
            )
            if isinstance(function_response, dict):
                tool_responses.append(
                    {
                        "role": "tool",
                        "tool_call_id": str(
                            function_response.get("id") or function_response.get("name") or ""
                        ),
                        "content": dumps(function_response.get("response")),
                    }
                )
    if text.strip() or parts or (role == "assistant" and tool_calls):
        message: dict[str, Any] = {"role": role, "content": text}
        if parts:
            combined: list[dict[str, Any]] = []
            if text.strip():
                combined.append({"type": "text", "text": text})
            combined.extend(parts)
            message["content"] = combined
        if tool_calls:
            message["tool_calls"] = tool_calls
        messages.append(message)
    messages.extend(tool_responses)


def _gemini_tools(tools: Any) -> list[dict[str, Any]] | None:
    if not isinstance(tools, list) or not tools:
        return None
    result: list[dict[str, Any]] = []
    for wrapper in tools:
        if not isinstance(wrapper, dict):
            continue
        declarations = (
            wrapper["functionDeclarations"]
            if "functionDeclarations" in wrapper
            else wrapper.get("function_declarations")
        )
        if not isinstance(declarations, list):
            continue
        for declaration in declarations:
            if not isinstance(declaration, dict):
                continue
            name = declaration.get("name")
            if not isinstance(name, str) or not name.strip():
                continue
            schema = (
                declaration["parameters"]
                if "parameters" in declaration
                else declaration.get("parametersJsonSchema")
            )
            description = declaration.get("description")
            result.append(
                {
                    "type": "function",
                    "function": {
                        "name": name,
                        "description": description if isinstance(description, str) else "",
                        "parameters": parameters(schema),
                    },
                }
            )
    return result or None


def gemini_chat_args(path_model: str, body: dict[str, Any]) -> dict[str, Any]:
    messages: list[dict[str, Any]] = []
    system = (
        body["systemInstruction"] if "systemInstruction" in body else body.get("system_instruction")
    )
    system_text = _gemini_text(system.get("parts")) if isinstance(system, dict) else ""
    if not system_text.strip() and isinstance(system, str):
        system_text = system
    if system_text.strip():
        messages.append({"role": "system", "content": system_text})
    contents = body.get("contents")
    if isinstance(contents, list):
        for content in contents:
            if isinstance(content, dict):
                _append_gemini_content(messages, content)
    if not messages:
        messages.append({"role": "user", "content": ""})
    config = (
        body["generationConfig"] if "generationConfig" in body else body.get("generation_config")
    )
    config = config if isinstance(config, dict) else {}
    max_tokens = int_or_none(config.get("maxOutputTokens"))
    if max_tokens is None:
        max_tokens = int_or_none(config.get("max_output_tokens"))
    return {
        "model": f"models/{path_model}",
        "messages": messages,
        "session_id": text_or(body.get("session_id"), ""),
        "max_tokens": max_tokens,
        "temperature": double_or_none(config.get("temperature")),
        "tools": _gemini_tools(body.get("tools")),
    }


def gemini_object(response: dict[str, Any] | None, requested_model: str) -> dict[str, Any]:
    model = response_model(response, requested_model)
    text = response_text(response)
    calls = response_tool_calls(response)
    parts: list[dict[str, Any]] = []
    if text.strip():
        parts.append({"text": text})
    for call in calls:
        parts.append(
            {"functionCall": {"name": call["name"], "args": parse_object(call["arguments"])}}
        )
    if not parts:
        parts.append({"text": ""})
    finish = "MAX_TOKENS" if response_finish(response).lower() == "length" and not calls else "STOP"
    prompt, completion, total = response_usage(response)
    return {
        "candidates": [
            {
                "content": {"role": "model", "parts": parts},
                "finishReason": finish,
                "index": 0,
            }
        ],
        "usageMetadata": {
            "promptTokenCount": prompt,
            "candidatesTokenCount": completion,
            "totalTokenCount": total,
        },
        "modelVersion": model,
        "x_relay": response_relay(response),
    }


# ------------------------------------------------------------------------------ Ollama


def _ollama_details(model: dict[str, Any]) -> dict[str, Any]:
    modality = str(model.get("modality") or "text")
    return {
        "parent_model": "",
        "format": "remote",
        "family": modality,
        "families": [modality],
        "parameter_size": "free",
        "quantization_level": "remote",
    }


def _modified_at(updated_at: Any) -> str:
    try:
        stamp = float(updated_at) / 1000.0 if updated_at else datetime.now(UTC).timestamp()
        if stamp <= 0:
            stamp = datetime.now(UTC).timestamp()
    except (TypeError, ValueError):
        stamp = datetime.now(UTC).timestamp()
    return datetime.fromtimestamp(stamp, tz=UTC).isoformat(timespec="seconds").replace(
        "+00:00", "Z"
    )


def ollama_tags(models: list[dict[str, Any]]) -> dict[str, Any]:
    items: list[dict[str, Any]] = []
    for model in models:
        model_id = str(model.get("id") or "")
        items.append(
            {
                "name": model_id,
                "model": model_id,
                "modified_at": _modified_at(model.get("updated_at")),
                "size": 0,
                "digest": "sha256:" + hashlib.sha256(model_id.encode("utf-8")).hexdigest(),
                "details": _ollama_details(model),
            }
        )
    return {"models": items}


def ollama_show_object(model: dict[str, Any]) -> dict[str, Any]:
    model_id = str(model.get("id") or "")
    modality = str(model.get("modality") or "text")
    return {
        "modelfile": f"# Managed by OpenRouter Relay: {model_id}",
        "parameters": "temperature 0.7",
        "template": "{{ .Prompt }}",
        "details": _ollama_details(model),
        "model_info": {"general.architecture": modality, "general.basename": model_id},
    }


def _ollama_messages(messages: Any) -> list[dict[str, Any]]:
    result: list[dict[str, Any]] = []
    if isinstance(messages, list):
        for item in messages:
            if not isinstance(item, dict):
                continue
            role = str(item.get("role") or "user")
            if role.lower() in ("tool", "assistant", "system"):
                role = role.lower()
            else:
                role = "user"
            content = item.get("content") if isinstance(item.get("content"), str) else ""
            message: dict[str, Any] = {"role": role, "content": content}
            parts: list[dict[str, Any]] = []
            images = item.get("images")
            if isinstance(images, list):
                for image in images:
                    if not isinstance(image, str) or not image.strip():
                        continue
                    url = (
                        image
                        if image.startswith("data:") or image.startswith("http")
                        else f"data:image/png;base64,{image}"
                    )
                    parts.append({"type": "image_url", "image_url": {"url": url}})
            if parts:
                combined: list[dict[str, Any]] = []
                if content.strip():
                    combined.append({"type": "text", "text": content})
                combined.extend(parts)
                message["content"] = combined
            raw_calls = item.get("tool_calls")
            if isinstance(raw_calls, list):
                calls: list[dict[str, Any]] = []
                for idx, call in enumerate(raw_calls):
                    if not isinstance(call, dict):
                        continue
                    function = (
                        call.get("function") if isinstance(call.get("function"), dict) else {}
                    )
                    args = function.get("arguments")
                    calls.append(
                        {
                            "id": str(call.get("id") or f"call_{idx}"),
                            "type": "function",
                            "function": {
                                "name": str(function.get("name") or ""),
                                "arguments": args if isinstance(args, str) else dumps(args or {}),
                            },
                        }
                    )
                if calls:
                    message["tool_calls"] = calls
            result.append(message)
    if not result:
        result.append({"role": "user", "content": ""})
    return result


def ollama_chat_args(body: dict[str, Any]) -> dict[str, Any]:
    options = body.get("options") if isinstance(body.get("options"), dict) else {}
    return {
        "model": text_or(body.get("model"), "auto"),
        "messages": _ollama_messages(body.get("messages")),
        "session_id": text_or(body.get("session_id"), ""),
        "max_tokens": int_or_none(options.get("num_predict")),
        "temperature": double_or_none(options.get("temperature")),
        "tools": None,
    }


def ollama_generate_args(body: dict[str, Any]) -> dict[str, Any]:
    options = body.get("options") if isinstance(body.get("options"), dict) else {}
    messages: list[dict[str, Any]] = []
    system = text_or(body.get("system"), "")
    if system.strip():
        messages.append({"role": "system", "content": system})
    messages.append({"role": "user", "content": text_or(body.get("prompt"), "")})
    return {
        "model": text_or(body.get("model"), "auto"),
        "messages": messages,
        "session_id": text_or(body.get("session_id"), ""),
        "max_tokens": int_or_none(options.get("num_predict")),
        "temperature": double_or_none(options.get("temperature")),
        "tools": None,
    }


def ollama_chat_chunk(
    response: dict[str, Any] | None, requested_model: str, done: bool, include_content: bool
) -> dict[str, Any]:
    message: dict[str, Any] = {
        "role": "assistant",
        "content": response_text(response) if include_content else "",
    }
    calls = response_tool_calls(response)
    if done and calls:
        message["tool_calls"] = [
            {"function": {"name": call["name"], "arguments": parse_object(call["arguments"])}}
            for call in calls
        ]
    result: dict[str, Any] = {
        "model": response_model(response, requested_model),
        "created_at": _iso_now(),
        "message": message,
        "done": done,
    }
    if done:
        prompt, completion, _ = response_usage(response)
        result.update(
            {
                "done_reason": response_finish(response),
                "total_duration": 0,
                "load_duration": 0,
                "prompt_eval_count": prompt,
                "eval_count": completion,
            }
        )
    return result


def ollama_generate_chunk(
    response: dict[str, Any] | None, requested_model: str, done: bool, include_content: bool
) -> dict[str, Any]:
    result: dict[str, Any] = {
        "model": response_model(response, requested_model),
        "created_at": _iso_now(),
        "response": response_text(response) if include_content else "",
        "done": done,
    }
    if done:
        prompt, completion, _ = response_usage(response)
        result.update(
            {
                "done_reason": response_finish(response),
                "context": [],
                "total_duration": 0,
                "load_duration": 0,
                "prompt_eval_count": prompt,
                "eval_count": completion,
            }
        )
    return result

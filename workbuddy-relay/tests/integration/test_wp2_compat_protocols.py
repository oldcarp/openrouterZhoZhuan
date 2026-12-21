from __future__ import annotations

import json

from fastapi.testclient import TestClient

from app.provider.openrouter import UpstreamError
from tests.conftest import (
    FakeProvider,
    auth_headers,
    refresh_model,
    register_user,
    upstream_response,
)


def _tool_upstream(
    text: str | None = None,
    name: str = "lookup",
    arguments: str = '{"q":"x"}',
    call_id: str = "toolu_1",
) -> dict:
    return {
        "id": "chatcmpl-tool",
        "object": "chat.completion",
        "model": "upstream-model",
        "choices": [
            {
                "index": 0,
                "message": {
                    "role": "assistant",
                    "content": text,
                    "tool_calls": [
                        {
                            "id": call_id,
                            "type": "function",
                            "function": {"name": name, "arguments": arguments},
                        }
                    ],
                },
                "finish_reason": "tool_calls",
            }
        ],
        "usage": {"prompt_tokens": 12, "completion_tokens": 8, "total_tokens": 20},
    }


def test_openai_responses_legacy_and_azure_aliases(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            upstream_response(content="hello"),
            upstream_response(content="hello-stream"),
            upstream_response(content="legacy"),
            upstream_response(content="legacy-stream"),
            upstream_response(content="azure"),
        ]
    )
    client, _, _ = client_factory(provider)
    token = register_user(client)
    headers = auth_headers(token)

    # Responses 非流式：instructions/input 块/工具映射 + x_relay
    response = client.post(
        "/v1/responses",
        headers=headers,
        json={
            "model": "gpt-5-codex",
            "previous_response_id": "resp_prev-1",
            "instructions": "be concise",
            "input": [
                {"role": "user", "content": [{"type": "input_text", "text": "hi"}]},
            ],
            "tools": [
                {
                    "type": "function",
                    "name": "lookup",
                    "description": "d",
                    "parameters": {"type": "object"},
                }
            ],
        },
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["object"] == "response"
    assert body["status"] == "completed"
    assert body["output_text"] == "hello"
    assert body["model"] == "z-ai/glm-5.3:free"
    assert body["id"].startswith("resp_")
    assert len(body["output"]) == 1
    assert body["output"][0]["type"] == "message"
    assert body["output"][0]["content"][0]["text"] == "hello"
    assert body["usage"]["input_tokens"] == 5
    assert body["usage"]["output_tokens"] == 3
    assert body["usage"]["total_tokens"] == 8
    assert body["x_relay"]["quota_used"] > 0

    captured_model, captured_payload = provider.chat_calls[0]
    assert captured_model == "z-ai/glm-5.3:free"
    assert [m["role"] for m in captured_payload["messages"]] == ["system", "user"]
    assert captured_payload["messages"][0]["content"] == "be concise"
    assert captured_payload["messages"][1]["content"] == "hi"
    assert captured_payload["tools"][0]["function"]["name"] == "lookup"

    # Responses 流式：合成事件序列
    stream = client.post(
        "/v1/responses",
        headers=headers,
        json={"model": "gpt-5", "input": "hi", "stream": True},
    )
    assert stream.status_code == 200
    assert stream.headers["content-type"].startswith("text/event-stream")
    text = stream.text
    for event in (
        "event: response.created",
        "event: response.in_progress",
        "event: response.output_item.added",
        "event: response.content_part.added",
        "event: response.output_text.delta",
        "event: response.output_text.done",
        "event: response.completed",
    ):
        assert event in text, event
    assert "hello-stream" in text

    # Legacy completions 非流式
    legacy = client.post(
        "/v1/completions",
        headers=headers,
        json={"model": "gpt-3.5-turbo-instruct", "prompt": "hello"},
    )
    assert legacy.status_code == 200
    legacy_body = legacy.json()
    assert legacy_body["object"] == "text_completion"
    assert legacy_body["choices"][0]["text"] == "legacy"
    assert legacy_body["choices"][0]["finish_reason"] == "stop"
    assert legacy_body["usage"]["total_tokens"] == 8
    assert provider.chat_calls[2][1]["messages"][0]["content"] == "hello"

    # Legacy 流式：单 chunk + [DONE]
    legacy_stream = client.post(
        "/v1/completions",
        headers=headers,
        json={"prompt": "hello", "stream": True},
    )
    assert legacy_stream.status_code == 200
    assert legacy_stream.headers["content-type"].startswith("text/event-stream")
    assert "legacy-stream" in legacy_stream.text
    assert "data: [DONE]" in legacy_stream.text

    # Azure 别名：deployment 作为模型名 + api-key 头
    azure = client.post(
        "/openai/deployments/my-deploy/chat/completions",
        headers={"api-key": token},
        json={"messages": [{"role": "user", "content": "hi"}]},
    )
    assert azure.status_code == 200, azure.text
    assert azure.json()["x_relay"]["model_used"] == "z-ai/glm-5.3:free"
    assert provider.chat_calls[4][0] == "z-ai/glm-5.3:free"


def test_responses_previous_response_id_continues_session(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[upstream_response(content="first"), upstream_response(content="second")]
    )
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))

    first = client.post(
        "/v1/responses", headers=headers, json={"model": "auto", "input": "hello one"}
    )
    assert first.status_code == 200
    first_id = first.json()["id"]
    assert first_id.startswith("resp_")

    second = client.post(
        "/v1/responses",
        headers=headers,
        json={"model": "auto", "input": "hello two", "previous_response_id": first_id},
    )
    assert second.status_code == 200
    assert second.json()["id"] == first_id
    roles = [m["role"] for m in provider.chat_calls[1][1]["messages"]]
    contents = [m["content"] for m in provider.chat_calls[1][1]["messages"]]
    assert roles == ["user", "assistant", "user"]
    assert contents == ["hello one", "first", "hello two"]


def test_anthropic_messages_tools_and_errors(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[_tool_upstream(), upstream_response(content="hello-anthropic")]
    )
    client, _, _ = client_factory(provider)
    token = register_user(client)
    headers = {"x-api-key": token}

    response = client.post(
        "/v1/messages",
        headers=headers,
        json={
            "model": "claude-sonnet-4",
            "max_tokens": 100,
            "system": [{"type": "text", "text": "sys"}],
            "messages": [
                {"role": "user", "content": "hi"},
                {
                    "role": "assistant",
                    "content": [
                        {"type": "tool_use", "id": "toolu_1", "name": "lookup", "input": {"q": "x"}}
                    ],
                },
                {
                    "role": "user",
                    "content": [
                        {"type": "tool_result", "tool_use_id": "toolu_1", "content": "result"}
                    ],
                },
            ],
            "tools": [
                {"name": "lookup", "description": "d", "input_schema": {"type": "object"}}
            ],
        },
    )
    assert response.status_code == 200, response.text
    message = response.json()
    assert message["type"] == "message"
    assert message["role"] == "assistant"
    assert message["stop_reason"] == "tool_use"
    assert message["model"] == "z-ai/glm-5.3:free"
    assert len(message["content"]) == 1
    tool_block = message["content"][0]
    assert tool_block["type"] == "tool_use"
    assert tool_block["name"] == "lookup"
    assert tool_block["input"] == {"q": "x"}
    assert tool_block["id"] == "toolu_1"
    assert message["usage"] == {"input_tokens": 12, "output_tokens": 8}

    payload = provider.chat_calls[0][1]
    assert [m["role"] for m in payload["messages"]] == ["system", "user", "assistant", "tool"]
    assert payload["messages"][0]["content"] == "sys"
    assert payload["messages"][1]["content"] == "hi"
    assert payload["messages"][2]["tool_calls"][0]["function"]["name"] == "lookup"
    assert payload["messages"][3]["tool_call_id"] == "toolu_1"
    assert payload["messages"][3]["content"] == "result"
    assert payload["tools"][0]["function"]["name"] == "lookup"
    assert payload["max_tokens"] == 100

    stream = client.post(
        "/v1/messages",
        headers=headers,
        json={
            "model": "claude",
            "max_tokens": 10,
            "stream": True,
            "messages": [{"role": "user", "content": "hi"}],
        },
    )
    assert stream.status_code == 200
    assert stream.headers["content-type"].startswith("text/event-stream")
    for event in (
        "event: message_start",
        "event: content_block_start",
        "event: content_block_delta",
        "event: content_block_stop",
        "event: message_delta",
        "event: message_stop",
    ):
        assert event in stream.text, event
    assert "hello-anthropic" in stream.text

    empty = client.post(
        "/v1/messages",
        headers=headers,
        json={"model": "claude", "max_tokens": 8, "messages": []},
    )
    assert empty.status_code == 400
    assert empty.json()["type"] == "error"
    assert empty.json()["error"]["type"] == "invalid_request_error"
    assert "messages" in empty.json()["error"]["message"]

    denied = client.post("/v1/messages", json={"model": "claude", "messages": []})
    assert denied.status_code == 401
    assert denied.json()["error"]["type"] == "authentication_error"


def test_gemini_models_generate_stream_and_errors(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            upstream_response(content="gemini answer"),
            upstream_response(content="gemini answer"),
            upstream_response(content="gemini answer"),
        ]
    )
    client, _, _ = client_factory(provider)
    token = register_user(client)

    denied = client.get("/v1beta/models")
    assert denied.status_code == 401
    denied_body = denied.json()
    assert denied_body["error"]["code"] == 401
    assert denied_body["error"]["status"] == "UNAUTHORIZED"

    listing = client.get("/v1beta/models", headers={"x-goog-api-key": token})
    assert listing.status_code == 200
    models = listing.json()["models"]
    assert any(item["name"].startswith("models/") for item in models)
    assert "generateContent" in models[0]["supportedGenerationMethods"]
    assert client.get(f"/v1beta/models?key={token}").status_code == 200

    payload = {
        "systemInstruction": {"parts": [{"text": "sys"}]},
        "contents": [{"role": "user", "parts": [{"text": "hello"}]}],
        "generationConfig": {"maxOutputTokens": 64, "temperature": 0.2},
        "tools": [
            {
                "functionDeclarations": [
                    {"name": "lookup", "description": "d", "parameters": {"type": "object"}}
                ]
            }
        ],
    }
    generated = client.post(
        "/v1beta/models/gemini-2.5-flash:generateContent",
        headers={"x-goog-api-key": token},
        json=payload,
    )
    assert generated.status_code == 200, generated.text
    body = generated.json()
    assert body["modelVersion"] == "z-ai/glm-5.3:free"
    assert body["candidates"][0]["content"]["role"] == "model"
    assert body["candidates"][0]["content"]["parts"][0]["text"] == "gemini answer"
    assert body["candidates"][0]["finishReason"] == "STOP"
    assert body["usageMetadata"]["promptTokenCount"] == 5
    assert body["usageMetadata"]["totalTokenCount"] == 8

    captured = provider.chat_calls[0][1]
    assert [m["role"] for m in captured["messages"]] == ["system", "user"]
    assert captured["messages"][0]["content"] == "sys"
    assert captured["max_tokens"] == 64
    assert captured["tools"][0]["function"]["name"] == "lookup"

    stream = client.post(
        "/v1beta/models/gemini-2.5-flash:streamGenerateContent",
        params={"alt": "sse"},
        headers={"x-goog-api-key": token},
        json={"contents": [{"role": "user", "parts": [{"text": "hello"}]}]},
    )
    assert stream.status_code == 200
    assert stream.headers["content-type"].startswith("text/event-stream")
    assert stream.text.startswith("data: ")
    assert "gemini answer" in stream.text

    json_stream = client.post(
        "/v1beta/models/gemini-2.5-flash:streamGenerateContent",
        headers={"x-goog-api-key": token},
        json={"contents": [{"role": "user", "parts": [{"text": "hello"}]}]},
    )
    assert json_stream.status_code == 200
    assert json_stream.headers["content-type"].startswith("application/json")
    assert json_stream.text.startswith("[")
    assert "gemini answer" in json_stream.text

    bad = client.post(
        "/v1beta/models/gemini-2.5-flash:generateContent",
        headers={"x-goog-api-key": token, "content-type": "application/json"},
        content=b"{",
    )
    assert bad.status_code == 400
    assert bad.json()["error"]["code"] == 400
    assert bad.json()["error"]["status"] == "BAD_REQUEST"


def test_ollama_endpoints_ndjson_and_options(client_factory) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("z-ai/glm-5.3:free"),
            refresh_model(
                "nvidia/nemotron-3.5-lightning:free",
                architecture={"input_modalities": ["text", "image"]},
            ),
        ],
        chat_queue=[
            upstream_response(content="ollama answer"),
            upstream_response(content="chat-stream"),
            upstream_response(content="generated-plain"),
            upstream_response(content="generated-stream"),
        ],
    )
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))
    refreshed = client.post("/v1/models/refresh", headers=headers)
    assert refreshed.status_code == 200, refreshed.text

    denied = client.get("/api/tags")
    assert denied.status_code == 401
    assert "error" in denied.json()

    tags = client.get("/api/tags", headers=headers)
    assert tags.status_code == 200
    first = tags.json()["models"][0]
    assert first["name"] == "z-ai/glm-5.3:free"
    assert first["model"] == "z-ai/glm-5.3:free"
    assert first["digest"].startswith("sha256:")
    assert first["details"]["family"] == "text"
    assert client.get("/api/version", headers=headers).json() == {
        "version": "openrouter-relay-compatible"
    }
    assert client.get("/api/ps", headers=headers).json() == {"models": []}
    show = client.post("/api/show", headers=headers, json={"model": "z-ai/glm-5.3:free"})
    assert show.status_code == 200
    assert "z-ai/glm-5.3:free" in show.json()["modelfile"]
    missing = client.post("/api/show", headers=headers, json={"model": "nope"})
    assert missing.status_code == 404
    assert missing.json() == {"error": "model not found"}

    chat = client.post(
        "/api/chat",
        headers=headers,
        json={
            "model": "llama3.2",
            "stream": False,
            "messages": [
                {"role": "user", "content": "look", "images": ["YWJj"]},
            ],
            "options": {"temperature": 0.3, "num_predict": 64},
        },
    )
    assert chat.status_code == 200, chat.text
    chat_body = chat.json()
    assert chat_body["done"] is True
    assert chat_body["message"]["content"] == "ollama answer"
    assert chat_body["prompt_eval_count"] == 5
    assert chat_body["eval_count"] == 3
    assert chat_body["model"] == "nvidia/nemotron-3.5-lightning:free"
    captured = provider.chat_calls[0][1]
    parts = captured["messages"][0]["content"]
    assert isinstance(parts, list)
    image_part = [p for p in parts if p.get("type") == "image_url"][0]
    assert image_part["image_url"]["url"] == "data:image/png;base64,YWJj"
    assert captured["max_tokens"] == 64

    streamed = client.post(
        "/api/chat",
        headers=headers,
        json={"model": "llama3.2", "messages": [{"role": "user", "content": "hi"}]},
    )
    assert streamed.status_code == 200
    assert streamed.headers["content-type"].startswith("application/x-ndjson")
    lines = [json.loads(line) for line in streamed.text.strip().splitlines()]
    assert len(lines) == 2
    assert lines[0]["done"] is False
    assert lines[0]["message"]["content"] == "chat-stream"
    assert lines[1]["done"] is True

    generated = client.post(
        "/api/generate",
        headers=headers,
        json={"model": "llama3.2", "prompt": "hello", "stream": False},
    )
    assert generated.status_code == 200
    assert generated.json()["response"] == "generated-plain"
    assert generated.json()["done"] is True

    generated_stream = client.post(
        "/api/generate", headers=headers, json={"prompt": "hello"}
    )
    assert generated_stream.status_code == 200
    gen_lines = [json.loads(line) for line in generated_stream.text.strip().splitlines()]
    assert len(gen_lines) == 2
    assert gen_lines[0]["response"] == "generated-stream"
    assert gen_lines[1]["done"] is True and gen_lines[1]["response"] == ""


def test_ollama_loopback_anonymous_only_when_enabled(client_factory) -> None:
    client, _, _ = client_factory(
        FakeProvider(),
        relay_compat_anonymous_loopback=True,
        relay_compat_local_token="ork_local_token_123456",
    )
    assert client.get("/api/tags").status_code == 401  # 非回环客户端（testclient）仍需 Key
    with TestClient(client.app, client=("127.0.0.1", 41234)) as loopback:
        tags = loopback.get("/api/tags")
        assert tags.status_code == 200
        assert "models" in tags.json()
        assert loopback.get("/v1beta/models").status_code == 401


def test_compat_protocol_error_wrappers(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            UpstreamError(500, "upstream_error", "boom"),
            UpstreamError(502, "upstream_error", "boom"),
        ]
    )
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))

    openai_denied = client.post("/v1/responses", json={})
    assert openai_denied.status_code == 401
    assert set(openai_denied.json()["error"]) == {"message", "type", "code"}
    assert openai_denied.json()["error"]["code"] == "unauthorized"

    failed = client.post("/v1/completions", headers=headers, json={"prompt": "boom"})
    assert failed.status_code == 503
    assert failed.json()["error"]["code"] == "service_unavailable"
    assert failed.json()["error"]["type"] == "service_unavailable"

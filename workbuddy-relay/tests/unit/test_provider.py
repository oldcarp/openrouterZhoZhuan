from __future__ import annotations

import json

import httpx
import pytest

from app.config import Settings
from app.provider.openrouter import OpenRouterClient, UpstreamError, classify_upstream


def test_upstream_error_classification() -> None:
    rate_limited = classify_upstream(429, "rate limit", 5000)
    assert rate_limited.code == "rate_limited"
    assert rate_limited.retry_after_ms == 5000
    assert classify_upstream(403, "model not available in your region").code == "region_blocked"
    assert classify_upstream(401, "bad key").code == "unauthorized"
    assert classify_upstream(504, "timeout").code == "timeout"
    invalid = classify_upstream(
        400, json.dumps({"error": {"message": "max_tokens is too large", "code": 400}})
    )
    assert invalid.code == "invalid_request"
    assert "max_tokens is too large" in invalid.message
    provider_error = classify_upstream(
        400,
        json.dumps(
            {
                "error": {
                    "message": "Provider returned error",
                    "code": 400,
                    "metadata": {
                        "provider_name": "Recursive",
                        "raw": json.dumps(
                            {"status": 400, "title": "Bad Request", "detail": "degraded"}
                        ),
                    },
                }
            }
        ),
    )
    assert provider_error.code == "upstream_provider_error"
    assert "Recursive" in provider_error.message and "degraded" in provider_error.message


def test_to_api_error_maps_region_and_rate_limit() -> None:
    assert UpstreamError(403, "region_blocked", "region").to_api_error().status_code == 403
    error = UpstreamError(429, "rate_limited", "slow down", 1234).to_api_error()
    assert error.status_code == 429
    assert error.retry_after_ms == 1234


@pytest.mark.asyncio
async def test_openrouter_client_fetches_models_chats_and_streams() -> None:
    requests: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        requests.append(request)
        assert request.headers.get("authorization") == "Bearer test-key"
        if request.url.path.endswith("/models"):
            return httpx.Response(
                200,
                json={
                    "data": [
                        {
                            "id": "z-ai/model:free",
                            "name": "Model",
                            "context_length": 4096,
                            "architecture": {"input_modalities": ["text"]},
                            "supported_parameters": ["tools"],
                            "pricing": {"prompt": "0", "completion": "0"},
                        }
                    ]
                },
            )
        if request.url.path.endswith("/chat/completions"):
            body = json.loads(request.content)
            if body.get("model") == "z-ai/rate:free":
                return httpx.Response(
                    429,
                    json={"error": {"message": "provider overloaded"}},
                    headers={"Retry-After": "7"},
                )
            if body.get("stream"):
                payload = 'data: {"choices":[{"delta":{"content":"hi"}}]}\n\ndata: [DONE]\n\n'
                return httpx.Response(
                    200,
                    content=payload.encode("utf-8"),
                    headers={"content-type": "text/event-stream"},
                )
            return httpx.Response(
                200,
                json={
                    "model": "upstream-model",
                    "choices": [{"message": {"role": "assistant", "content": "ok"}}],
                    "usage": {"total_tokens": 3},
                },
            )
        return httpx.Response(404)

    settings = Settings(
        runtime_mode="test",
        openrouter_api_key="test-key",
        openrouter_base_url="https://upstream.test/api/v1",
    )
    client = OpenRouterClient(settings, transport=httpx.MockTransport(handler))
    try:
        models = await client.fetch_models()
        assert models[0]["id"] == "z-ai/model:free"

        chat = await client.chat("z-ai/model:free", {"messages": []})
        assert chat["model"] == "upstream-model"
        with pytest.raises(UpstreamError) as raised:
            await client.chat("z-ai/rate:free", {"messages": []})
        assert raised.value.status_code == 429
        assert raised.value.retry_after_ms == 7000

        stream = await client.start_stream("z-ai/model:free", {"messages": []})
        lines = [line async for line in stream.aiter_lines()]
        assert any("data:" in line for line in lines)
        assert lines[-1] == "data: [DONE]" or lines[-1] == ""
    finally:
        await client.aclose()

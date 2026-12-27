from __future__ import annotations

import asyncio
import json

from tests.conftest import (
    FakeProvider,
    auth_headers,
    refresh_model,
    register_user,
    upstream_response,
)


def _loop_text() -> str:
    return "确认没有抓取.原因：代理未生效.下一步：管理员设置代理并重启 exe.好的. " * 5


def _prepare_catalog(client, admin_headers) -> None:
    assert client.post("/v1/models/refresh", headers=admin_headers).status_code == 200
    # 让 flint-v1.1 优先于 flint-latest，确保先命中可能退化的模型
    updated = client.put(
        "/v1/admin/models/priority",
        headers=admin_headers,
        json={"modelId": "~recursive/flint-latest:free", "priority": 1},
    )
    assert updated.status_code == 200


def test_non_stream_degenerate_output_switches_to_next_candidate(client_factory) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("recursive/flint-v1.1:free"),
            refresh_model("~recursive/flint-latest:free"),
        ],
        chat_queue=[
            upstream_response(model="recursive/flint-v1.1:free", content=_loop_text()),
            upstream_response(model="~recursive/flint-latest:free", content="正常回复"),
        ],
    )
    client, _, _ = client_factory(provider)
    admin = auth_headers(register_user(client, "admin"))
    _prepare_catalog(client, admin)
    services = client.app.state.services

    response = client.post(
        "/v1/chat/completions",
        headers=admin,
        json={"model": "auto", "messages": [{"role": "user", "content": "生成关卡"}]},
    )
    assert response.status_code == 200, response.text
    data = response.json()
    assert data["model"] == "~recursive/flint-latest:free"
    assert data["choices"][0]["message"]["content"] == "正常回复"
    assert data["x_relay"]["switched"] is True
    assert [model for model, _ in provider.chat_calls] == [
        "recursive/flint-v1.1:free",
        "~recursive/flint-latest:free",
    ]
    assert services.models.find("recursive/flint-v1.1:free")["health_score"] == 0.0
    switches = client.get("/v1/switches", headers=admin).json()
    assert switches[0]["errorType"] == "degenerate_output"
    assert switches[0]["upstreamStatus"] == 502
    failures = client.get("/v1/admin/failures", headers=admin).json()["items"]
    assert any(
        item.get("errorCode") == "degenerate_output"
        and item.get("modelId") == "recursive/flint-v1.1:free"
        for item in failures
    )


def test_non_stream_degenerate_output_all_candidates_returns_503(client_factory) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("recursive/flint-v1.1:free"),
            refresh_model("~recursive/flint-latest:free"),
        ],
        chat_queue=[
            upstream_response(model="recursive/flint-v1.1:free", content=_loop_text()),
            upstream_response(model="~recursive/flint-latest:free", content=_loop_text()),
        ],
    )
    client, _, _ = client_factory(provider)
    admin = auth_headers(register_user(client, "admin"))
    _prepare_catalog(client, admin)

    response = client.post(
        "/v1/chat/completions",
        headers=admin,
        json={"model": "auto", "messages": [{"role": "user", "content": "生成关卡"}]},
    )
    assert response.status_code == 503
    assert response.json()["code"] == "service_unavailable"
    assert len(provider.chat_calls) == 2


def test_stream_degenerate_output_aborts_and_marks_model_unhealthy(client_factory) -> None:
    stream_lines = [
        "data: "
        + json.dumps(
            {
                "id": f"chunk-{index}",
                "model": "upstream-stream",
                "choices": [{"index": 0, "delta": {"content": "5. "}}],
            }
        )
        for index in range(400)
    ] + ["data: [DONE]"]
    provider = FakeProvider(
        models=[
            refresh_model("recursive/flint-v1.1:free"),
            refresh_model("~recursive/flint-latest:free"),
        ],
        stream_queue=[stream_lines],
    )
    client, _, _ = client_factory(provider)
    admin = auth_headers(register_user(client, "admin"))
    _prepare_catalog(client, admin)
    services = client.app.state.services

    response = client.post(
        "/v1/chat/completions",
        headers=admin,
        json={
            "model": "auto",
            "stream": True,
            "messages": [{"role": "user", "content": "生成关卡"}],
        },
    )
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/event-stream")
    assert '"code":"degenerate_output"' in response.text
    assert "data: [DONE]" not in response.text
    # 在约 600 字符处触发中止，远早于完整 1200 字符重复流
    assert response.text.count('"content":"5. "') < 300
    assert [model for model, _ in provider.stream_calls] == ["recursive/flint-v1.1:free"]
    assert services.models.find("recursive/flint-v1.1:free")["health_score"] == 0.0


class _SlowStream:
    def __init__(self) -> None:
        self.closed = False

    async def aiter_lines(self):
        first = {
            "id": "chunk-1",
            "model": "upstream-stream",
            "choices": [{"index": 0, "delta": {"content": "你好"}}],
        }
        yield "data: " + json.dumps(first)
        await asyncio.sleep(0.5)
        second = {
            "id": "chunk-2",
            "model": "upstream-stream",
            "choices": [{"index": 0, "delta": {"content": "世界"}}],
        }
        yield "data: " + json.dumps(second)
        yield "data: [DONE]"

    async def aclose(self) -> None:
        self.closed = True


class _SlowProvider(FakeProvider):
    async def start_stream(self, model_id, payload):
        self.stream_calls.append((model_id, payload))
        return _SlowStream()


def test_stream_total_timeout_aborts_and_records_failure(client_factory) -> None:
    provider = _SlowProvider(models=[refresh_model("recursive/flint-v1.1:free")])
    client, _, _ = client_factory(
        provider,
        relay_stream_timeout_ms=80,
        relay_daily_model_check_interval_seconds=0,
    )
    admin = auth_headers(register_user(client, "admin"))
    assert client.post("/v1/models/refresh", headers=admin).status_code == 200
    services = client.app.state.services

    response = client.post(
        "/v1/chat/completions",
        headers=admin,
        json={
            "model": "auto",
            "stream": True,
            "messages": [{"role": "user", "content": "你好"}],
        },
    )
    assert response.status_code == 200
    assert '"code":"stream_timeout"' in response.text
    assert "data: [DONE]" not in response.text
    assert services.models.find("recursive/flint-v1.1:free")["health_score"] == 0.0

    failures = client.get("/v1/admin/failures", headers=admin)
    assert failures.status_code == 200
    items = failures.json()["items"]
    assert any(item.get("errorCode") == "stream_timeout" for item in items)


def test_vision_empty_response_switches_and_records_failure(client_factory) -> None:
    vision_arch = {"input_modalities": ["text", "image"]}
    provider = FakeProvider(
        models=[
            refresh_model("nvidia/nemotron-3.5-super-vl:free", architecture=vision_arch),
            refresh_model(
                "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
                architecture=vision_arch,
            ),
        ],
        chat_queue=[
            upstream_response(model="nvidia/nemotron-3.5-super-vl:free", content=""),
            upstream_response(
                model="nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
                content="a cat",
            ),
        ],
    )
    client, _, _ = client_factory(provider, relay_daily_model_check_interval_seconds=0)
    admin = auth_headers(register_user(client, "admin"))
    assert client.post("/v1/models/refresh", headers=admin).status_code == 200
    services = client.app.state.services
    assert services.models.find("nvidia/nemotron-3.5-super-vl:free")["china_available"] is True
    services.models.update_health(
        "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
        100.0,
        mark_probed=True,
        available=True,
    )
    updated = client.put(
        "/v1/admin/models/priority",
        headers=admin,
        json={"modelId": "nvidia/nemotron-3.5-super-vl:free", "priority": 0},
    )
    assert updated.status_code == 200

    response = client.post(
        "/v1/chat/completions",
        headers=admin,
        json={
            "model": "auto",
            "messages": [
                {
                    "role": "user",
                    "content": [
                        {"type": "text", "text": "what"},
                        {
                            "type": "image_url",
                            "image_url": {"url": "data:image/png;base64,AAAA"},
                        },
                    ],
                }
            ],
        },
    )
    assert response.status_code == 200, response.text
    data = response.json()
    assert data["model"] == "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free"
    assert data["choices"][0]["message"]["content"] == "a cat"
    assert data["x_relay"]["switched"] is True
    assert [model for model, _ in provider.chat_calls] == [
        "nvidia/nemotron-3.5-super-vl:free",
        "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
    ]
    assert services.models.find("nvidia/nemotron-3.5-super-vl:free")["health_score"] == 0.0
    failures = client.get("/v1/admin/failures", headers=admin).json()["items"]
    assert any(
        item.get("errorCode") == "empty_response"
        and item.get("modelId") == "nvidia/nemotron-3.5-super-vl:free"
        for item in failures
    )

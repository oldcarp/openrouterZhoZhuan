from __future__ import annotations

import json

from sqlalchemy import select

from app.db import API_KEYS
from app.main import create_app
from app.provider.openrouter import UpstreamError
from tests.conftest import (
    FakeProvider,
    auth_headers,
    make_settings,
    refresh_model,
    region_error,
    register_user,
    upstream_response,
)


def test_health_auth_roles_and_key_hash_storage(client_factory) -> None:
    client, settings, _ = client_factory()
    assert client.get("/healthz").json() == {"status": "UP"}
    assert client.get("/actuator/health").json() == {"status": "UP"}
    info = client.get("/actuator/info").json()
    assert info["build"]["artifact"] == "openrouter-relay"
    assert info["build"]["version"] == "0.1.0"
    assert info["runtime"]["python"].startswith("3.")
    assert info["runtime"]["pid"] > 0
    assert "rssMb" in info["runtime"]
    assert client.get("/v1/models").status_code == 401

    admin_token = register_user(client, "admin")
    headers = auth_headers(admin_token)
    models = client.get("/v1/models", headers=headers)
    assert models.status_code == 200
    assert models.json()["object"] == "list"
    assert len(models.json()["data"]) == 2
    assert all(item["chinaAvailable"] for item in models.json()["data"])
    assert client.get("/v1/admin/models", headers=headers).status_code == 200

    normal_token = register_user(client, "normal-user")
    normal_headers = auth_headers(normal_token)
    assert client.get("/v1/admin/models", headers=normal_headers).status_code == 403
    created = client.post("/v1/auth/keys", headers=normal_headers, json={"name": "second"})
    assert created.status_code == 200
    second_key_id = created.json()["apiKeyId"]
    assert client.get("/v1/auth/keys", headers=normal_headers).json()["totalElements"] == 2
    assert (
        client.delete(f"/v1/auth/keys/{second_key_id}", headers=normal_headers).status_code == 200
    )

    services = client.app.state.services
    with services.database.engine.connect() as conn:
        hashes = [row[0] for row in conn.execute(select(API_KEYS.c.key_hash)).all()]
    assert all(len(value) == 64 for value in hashes)
    assert admin_token not in hashes


def test_model_refresh_imports_free_models_and_uses_bootstrap_availability(client_factory) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("z-ai/alpha:free"),
            refresh_model("vendor/blocked:free"),
            refresh_model("z-ai/paid-model"),
        ]
    )
    client, _, _ = client_factory(provider)
    token = register_user(client)
    headers = auth_headers(token)

    refreshed = client.post("/v1/models/refresh", headers=headers)
    assert refreshed.status_code == 200
    assert set(refreshed.json()["models"]) == {"z-ai/alpha:free", "vendor/blocked:free"}
    status = client.get("/v1/models/status", headers=headers)
    assert status.status_code == 200
    assert [item["model_id"] for item in status.json()] == ["z-ai/alpha:free"]
    assert status.json()[0]["china_available"] is True
    blocked = client.app.state.services.models.find("vendor/blocked:free")
    assert blocked is not None and blocked["china_available"] is False


def test_non_stream_failover_records_quota_switch_and_session(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            region_error(),
            upstream_response(model="upstream-glm-latest", content="failover-ok"),
        ]
    )
    client, _, _ = client_factory(provider)
    token = register_user(client)
    headers = auth_headers(token)

    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={
            "model": "auto",
            "messages": [{"role": "user", "content": "hello"}],
            "max_tokens": 16,
        },
    )
    assert response.status_code == 200, response.text
    payload = response.json()
    assert payload["choices"][0]["message"]["content"] == "failover-ok"
    assert payload["model"] == "~z-ai/glm-latest:free"
    relay = payload["x_relay"]
    assert relay["switched"] is True
    assert relay["model_used"] == "~z-ai/glm-latest:free"
    assert relay["upstream_model"] == "upstream-glm-latest"
    assert relay["quota_used"] == 8
    assert relay["quota_limit"] == 1_000_000_000
    assert [call[0] for call in provider.chat_calls] == [
        "z-ai/glm-5.3:free",
        "~z-ai/glm-latest:free",
    ]

    session = client.get(f"/v1/sessions/{relay['session_id']}", headers=headers)
    assert session.status_code == 200
    messages = session.json()["messages"]
    assert messages[-1]["role"] == "assistant"
    assert messages[-1]["content"] == "failover-ok"
    assert messages[-1]["model"] == "~z-ai/glm-latest:free"

    switches = client.get("/v1/switches", headers=headers)
    assert switches.status_code == 200
    assert switches.json()[0]["reason"] == "region_blocked"
    assert switches.json()[0]["upstreamStatus"] == 403
    assert switches.json()[0]["status"] == "success"


def test_429_retries_once_then_switches_and_marks_cooldown(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            UpstreamError(429, "rate_limited", "slow down", 0),
            UpstreamError(429, "rate_limited", "slow down", 0),
            upstream_response(model="fallback-after-429", content="recovered"),
        ]
    )
    client, _, _ = client_factory(provider)
    token = register_user(client)
    headers = auth_headers(token)

    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={
            "model": "auto",
            "messages": [{"role": "user", "content": "hello"}],
        },
    )
    assert response.status_code == 200, response.text
    assert response.json()["choices"][0]["message"]["content"] == "recovered"
    assert response.json()["x_relay"]["switched"] is True
    assert [call[0] for call in provider.chat_calls] == [
        "z-ai/glm-5.3:free",
        "z-ai/glm-5.3:free",
        "~z-ai/glm-latest:free",
    ]
    services = client.app.state.services
    first_model = services.models.find("z-ai/glm-5.3:free")
    assert first_model is not None
    assert first_model["rate_limited_until"] is not None
    switches = client.get("/v1/switches", headers=headers).json()
    assert switches[0]["reason"] == "rate_limited"
    assert switches[0]["upstreamStatus"] == 429


def test_non_retryable_400_does_not_switch(client_factory) -> None:
    provider = FakeProvider(chat_queue=[UpstreamError(400, "invalid_request", "bad request")])
    client, _, _ = client_factory(provider)
    token = register_user(client)
    response = client.post(
        "/v1/chat/completions",
        headers=auth_headers(token),
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert response.status_code == 400
    assert response.json()["code"] == "invalid_request"
    assert len(provider.chat_calls) == 1


def test_provider_side_400_switches_instead_of_failing(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            UpstreamError(
                400,
                "upstream_provider_error",
                "上游模型服务异常: Provider returned error provider=Recursive",
            ),
            upstream_response(model="flint", content="recovered"),
        ]
    )
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))
    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert response.status_code == 200, response.text
    assert response.json()["x_relay"]["switched"] is True
    assert len(provider.chat_calls) == 2
    switches = client.get("/v1/switches", headers=headers).json()
    assert switches[0]["upstreamStatus"] == 400
    assert switches[0]["errorType"] == "upstream_provider_error"
    assert "Recursive" in switches[0]["errorMessage"]
    services = client.app.state.services
    assert services.models.find("z-ai/glm-5.3:free")["health_score"] == 0.0


def test_streaming_failover_emits_x_relay_usage_and_done(client_factory) -> None:
    stream_lines = [
        "data: "
        + json.dumps(
            {
                "id": "chunk-1",
                "model": "upstream-stream",
                "choices": [{"index": 0, "delta": {"content": "hello"}}],
            }
        ),
        "data: "
        + json.dumps(
            {
                "id": "chunk-2",
                "model": "upstream-stream",
                "choices": [{"index": 0, "delta": {}}],
                "usage": {
                    "prompt_tokens": 5,
                    "completion_tokens": 2,
                    "total_tokens": 7,
                },
            }
        ),
        "data: [DONE]",
    ]
    provider = FakeProvider(stream_queue=[region_error(), stream_lines])
    client, _, _ = client_factory(provider)
    token = register_user(client)
    headers = auth_headers(token)

    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={
            "model": "auto",
            "stream": True,
            "messages": [{"role": "user", "content": "hello"}],
        },
    )
    assert response.status_code == 200, response.text
    assert response.headers["content-type"].startswith("text/event-stream")
    assert "hello" in response.text
    assert "x_relay" in response.text
    assert '"quota_used":7' in response.text
    assert "data: [DONE]" in response.text
    assert [call[0] for call in provider.stream_calls] == [
        "z-ai/glm-5.3:free",
        "~z-ai/glm-latest:free",
    ]


def test_startup_creates_nested_data_directory(tmp_path) -> None:
    nested = tmp_path / "deep" / "data"
    settings = make_settings(nested)
    app = create_app(settings, provider=FakeProvider())
    try:
        assert nested.is_dir()
    finally:
        app.state.services.database.dispose()


def test_ip_rate_limit_ignores_untrusted_forwarded_for(client_factory) -> None:
    client, settings, _ = client_factory(relay_rate_limit_ip_rpm=1000)
    services = client.app.state.services
    registered = services.auth.register("rate-user", "rate-user@example.test", "password123")
    token = registered["apiKey"]
    settings.relay_rate_limit_ip_rpm = 1
    headers = auth_headers(token)

    assert client.get("/v1/models", headers=headers).status_code == 200
    blocked = client.get(
        "/v1/models",
        headers={**headers, "X-Forwarded-For": "198.51.100.9"},
    )
    assert blocked.status_code == 429
    assert blocked.json()["code"] == "rate_limited"


def test_compat_key_headers_take_precedence_over_gateway_authorization(client_factory) -> None:
    client, _, _ = client_factory()
    token = register_user(client, "admin")
    # 模拟 WorkBuddy 平台网关注入的 Authorization 覆盖客户端 Bearer 的场景
    response = client.get(
        "/v1/models",
        headers={"Authorization": "Bearer platform-injected", "x-relay-api-key": token},
    )
    assert response.status_code == 200
    assert client.get("/v1/models", headers={"x-api-key": token}).status_code == 200
    assert client.get(f"/v1/models?key={token}").status_code == 200
    # WorkBuddy 自定义模型客户端会同时发送被网关改写的 X-API-Key/Authorization 与 URL 查询 key
    response = client.get(
        f"/v1/models?key={token}",
        headers={"x-api-key": "platform-injected", "Authorization": "Bearer injected"},
    )
    assert response.status_code == 200

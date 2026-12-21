from __future__ import annotations

import asyncio
import json

from sqlalchemy import create_engine, inspect, select, text, update

from app.db import (
    API_KEYS,
    ARCHIVED_SESSIONS,
    METADATA,
    RELAY_LOCKS,
    SCHEMA_MIGRATIONS,
    SESSIONS,
    Database,
    utc_now_ms,
)
from app.provider.openrouter import UpstreamError
from tests.conftest import (
    FakeProvider,
    auth_headers,
    refresh_model,
    region_error,
    register_user,
    upstream_response,
)


def test_login_errors_key_lifecycle_revocation_and_storage(client_factory) -> None:
    client, _, _ = client_factory()
    token = register_user(client, "admin")
    wrong = client.post(
        "/v1/auth/login", json={"username": "admin", "password": "wrong-password"}
    )
    assert wrong.status_code == 401
    right = client.post(
        "/v1/auth/login", json={"username": "admin", "password": "password123"}
    )
    assert right.status_code == 200
    assert "hash" not in right.text.lower()

    created = client.post(
        "/v1/auth/keys", headers=auth_headers(token), json={"name": "lifecycle", "rateLimitRpm": 30}
    )
    assert created.status_code == 200
    key_id = created.json()["apiKeyId"]
    new_token = created.json()["apiKey"]
    assert client.get("/v1/models", headers={"x-api-key": new_token}).status_code == 200
    listed = client.get("/v1/auth/keys", headers=auth_headers(token)).json()
    assert any(
        item["id"] == key_id and item["prefix"] == new_token[:16] for item in listed["items"]
    )

    revoked = client.delete(f"/v1/auth/keys/{key_id}", headers=auth_headers(token))
    assert revoked.status_code == 200
    blocked = client.get("/v1/models", headers={"x-api-key": new_token})
    assert blocked.status_code == 401

    services = client.app.state.services
    with services.database.engine.connect() as conn:
        rows = conn.execute(select(API_KEYS.c.key_hash, API_KEYS.c.prefix)).all()
    assert all(len(row[0]) == 64 for row in rows)
    assert all(new_token != row[0] for row in rows)


def test_explicit_model_and_unknown_model_auto_route(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            upstream_response(content="explicit"),
            upstream_response(content="auto"),
        ]
    )
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))
    explicit = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={
            "model": "z-ai/glm-5.3:free",
            "messages": [{"role": "user", "content": "hello"}],
        },
    )
    assert explicit.status_code == 200
    assert provider.chat_calls[0][0] == "z-ai/glm-5.3:free"
    unknown = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "gpt-4o", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert unknown.status_code == 200
    # WP-3 调度引入后 quota_usage 规则会优先选择当日未使用的模型，未知模型仍被自动路由
    assert provider.chat_calls[1][0] in {"z-ai/glm-5.3:free", "~z-ai/glm-latest:free"}


def test_unknown_model_rejected_when_auto_route_disabled(client_factory) -> None:
    provider = FakeProvider()
    client, _, _ = client_factory(provider, relay_compat_auto_route_unknown_models=False)
    headers = auth_headers(register_user(client))
    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "gpt-4o", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert response.status_code == 404
    assert response.json()["code"] == "not_found"
    assert provider.chat_calls == []


def test_capability_filter_selects_tools_and_reasoning_models(client_factory) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("z-ai/plain:free", supported_parameters=[]),
            refresh_model("z-ai/full:free", supported_parameters=["tools", "reasoning"]),
        ],
        chat_queue=[
            upstream_response(content="tools-ok"),
            upstream_response(content="reasoning-ok"),
        ],
    )
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))
    assert client.post("/v1/models/refresh", headers=headers).status_code == 200
    tools = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={
            "model": "auto",
            "messages": [{"role": "user", "content": "hello"}],
            "tools": [{"type": "function", "function": {"name": "lookup"}}],
        },
    )
    assert tools.status_code == 200, tools.text
    assert provider.chat_calls[0][0] == "z-ai/full:free"
    reasoning = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={
            "model": "auto",
            "metadata": {"reasoning": True},
            "messages": [{"role": "user", "content": "hello"}],
        },
    )
    assert reasoning.status_code == 200, reasoning.text
    assert provider.chat_calls[1][0] == "z-ai/full:free"


def test_capability_filter_returns_503_when_no_candidate(client_factory) -> None:
    provider = FakeProvider(models=[refresh_model("z-ai/plain:free", supported_parameters=[])])
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))
    assert client.post("/v1/models/refresh", headers=headers).status_code == 200
    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={
            "model": "auto",
            "messages": [{"role": "user", "content": "hello"}],
            "tools": [{"type": "function", "function": {"name": "lookup"}}],
        },
    )
    assert response.status_code == 503
    assert response.json()["code"] == "service_unavailable"


def test_session_isolation_and_quota_increment(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            upstream_response(content="one"),
            upstream_response(content="two"),
        ]
    )
    client, _, _ = client_factory(provider)
    alice = auth_headers(register_user(client, "alice"))
    bob = auth_headers(register_user(client, "bob"))
    first = client.post(
        "/v1/chat/completions",
        headers=alice,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert first.status_code == 200
    session_id = first.json()["x_relay"]["session_id"]
    quota_one = first.json()["x_relay"]["quota_used"]

    second = client.post(
        "/v1/chat/completions",
        headers=alice,
        json={
            "model": "auto",
            "session_id": session_id,
            "messages": [{"role": "user", "content": "follow up"}],
        },
    )
    assert second.status_code == 200
    assert second.json()["x_relay"]["session_id"] == session_id
    assert second.json()["x_relay"]["quota_used"] > quota_one

    hidden = client.get(f"/v1/sessions/{session_id}", headers=bob)
    assert hidden.status_code == 404
    assert "hello" not in hidden.text


def test_switch_records_visible_to_owner_and_admin_only(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            region_error(),
            upstream_response(content="a-ok"),
            region_error(),
            upstream_response(content="b-ok"),
        ]
    )
    client, _, _ = client_factory(provider)
    admin_token = register_user(client, "admin")
    alice_token = register_user(client, "alice")
    bob_token = register_user(client, "bob")
    for token in (alice_token, bob_token):
        response = client.post(
            "/v1/chat/completions",
            headers=auth_headers(token),
            json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
        )
        assert response.status_code == 200, response.text
    alice_switches = client.get("/v1/switches", headers=auth_headers(alice_token)).json()
    bob_switches = client.get("/v1/switches", headers=auth_headers(bob_token)).json()
    admin_switches = client.get("/v1/switches", headers=auth_headers(admin_token)).json()
    assert len(alice_switches) == 1
    assert len(bob_switches) == 1
    assert len(admin_switches) == 2
    assert alice_switches[0]["userId"] != bob_switches[0]["userId"]


def test_429_prefers_retry_after_header_for_backoff(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            UpstreamError(429, "rate_limited", "slow down", 1000),
            UpstreamError(429, "rate_limited", "slow down", 1000),
            upstream_response(content="after-retry"),
        ]
    )
    client, _, _ = client_factory(provider, relay_429_backoff_ms=30_000)
    headers = auth_headers(register_user(client))
    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert response.status_code == 200, response.text
    assert response.json()["x_relay"]["switched"] is True
    assert [call[0] for call in provider.chat_calls] == [
        "z-ai/glm-5.3:free",
        "z-ai/glm-5.3:free",
        "~z-ai/glm-latest:free",
    ]
    model = client.app.state.services.models.find("z-ai/glm-5.3:free")
    assert model is not None and model["rate_limited_until"] is not None
    remaining = model["rate_limited_until"] - utc_now_ms()
    assert 0 <= remaining < 5_000


def test_5xx_and_timeout_switch_and_update_health(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            UpstreamError(502, "upstream_error", "bad gateway"),
            upstream_response(content="recovered"),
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
    services = client.app.state.services
    assert services.models.find("z-ai/glm-5.3:free")["health_score"] == 0.0
    assert client.get("/v1/switches", headers=headers).json()[0]["reason"] == "upstream_error"


def test_timeout_reason_and_401_not_retried(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            UpstreamError(504, "timeout", "upstream timeout"),
            upstream_response(content="ok"),
        ]
    )
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))
    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert response.status_code == 200
    assert client.get("/v1/switches", headers=headers).json()[0]["reason"] == "timeout"

    provider_401 = FakeProvider(chat_queue=[UpstreamError(401, "unauthorized", "bad key")])
    client2, _, _ = client_factory(provider_401)
    headers2 = auth_headers(register_user(client2, "second-admin"))
    unauthorized = client2.post(
        "/v1/chat/completions",
        headers=headers2,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert unauthorized.status_code == 401
    assert unauthorized.json()["code"] == "unauthorized"
    assert len(provider_401.chat_calls) == 1


def test_all_candidates_fail_returns_503_without_secret_leak(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            UpstreamError(500, "upstream_error", "first failed"),
            UpstreamError(500, "upstream_error", "second failed"),
        ]
    )
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))
    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert response.status_code == 503
    assert response.json()["code"] == "service_unavailable"
    assert "Traceback" not in response.text
    assert "Bearer" not in response.text


class BrokenStream:
    def __init__(self) -> None:
        self.closed = False

    async def aiter_lines(self):
        try:
            yield (
                'data: {"model":"upstream","choices":[{"delta":{"content":"partial"}}]}'
            )
            raise RuntimeError("upstream stream interrupted")
        finally:
            await self.aclose()

    async def aclose(self) -> None:
        self.closed = True


class BrokenStreamProvider(FakeProvider):
    async def start_stream(self, model_id: str, payload: dict):
        self.stream_calls.append((model_id, payload))
        return BrokenStream()


def test_stream_midstream_failure_releases_slot_and_does_not_switch(client_factory) -> None:
    provider = BrokenStreamProvider()
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))
    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "stream": True, "messages": [{"role": "user", "content": "hi"}]},
    )
    assert response.status_code == 200
    assert "partial" in response.text
    assert "data: [DONE]" in response.text
    assert len(provider.stream_calls) == 1
    services = client.app.state.services
    with services.database.engine.connect() as conn:
        leftover = conn.execute(
            select(RELAY_LOCKS.c.lock_key).where(RELAY_LOCKS.c.lock_key.like("upstream:slot:%"))
        ).all()
    assert leftover == []
    assert services.metrics.render().decode("utf-8").count("relay_upstream_queue_active 0.0") == 1


def test_model_refresh_imports_all_free_models_with_dynamic_availability(client_factory) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("z-ai/glm-5.3:free"),
            refresh_model("nvidia/nemotron-3.5-lightning:free"),
            refresh_model("~recursive/flint-latest:free"),
            refresh_model(
                "nvidia/nemotron-3.5-super-vl:free",
                architecture={"input_modalities": ["text", "image"]},
            ),
            refresh_model("google/gemma-4-31b-it:free"),
            refresh_model("nvidia/nemotron-3-ultra-550b-a55b:free"),
        ]
    )
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))
    refreshed = client.post("/v1/models/refresh", headers=headers)
    assert refreshed.status_code == 200
    ids = set(refreshed.json()["models"])
    assert ids == {
        "z-ai/glm-5.3:free",
        "nvidia/nemotron-3.5-lightning:free",
        "~recursive/flint-latest:free",
        "nvidia/nemotron-3.5-super-vl:free",
        "google/gemma-4-31b-it:free",
        "nvidia/nemotron-3-ultra-550b-a55b:free",
    }
    status_ids = {
        item["model_id"] for item in client.get("/v1/models/status", headers=headers).json()
    }
    assert status_ids == {
        "z-ai/glm-5.3:free",
        "nvidia/nemotron-3.5-lightning:free",
        "~recursive/flint-latest:free",
        "nvidia/nemotron-3.5-super-vl:free",
    }
    services = client.app.state.services
    gemma = services.models.find("google/gemma-4-31b-it:free")
    assert gemma is not None and gemma["china_available"] is False


def test_daily_model_check_refreshes_catalog_without_prior_manual_refresh(
    client_factory,
) -> None:
    provider = FakeProvider(
        models=[refresh_model("z-ai/alpha:free")],
        probe_results=[True, False, True],
    )
    client, _, _ = client_factory(provider, relay_daily_model_check_interval_seconds=0)
    headers = auth_headers(register_user(client))
    result = asyncio.run(client.app.state.services.maintenance.daily_model_check(provider))
    assert result["status"] == "ok"
    assert result["models"] == 1
    assert result["available"] == 1
    assert result["probes"] == 3
    model = client.app.state.services.models.find("z-ai/alpha:free")
    assert model is not None and model["china_available"] is True
    listed = {item["id"] for item in client.get("/v1/models", headers=headers).json()["data"]}
    assert listed == {"z-ai/alpha:free"}


def test_archive_cleanup_boundaries_dry_run_and_limit_guard(client_factory) -> None:
    provider = FakeProvider(chat_queue=[upstream_response(content="ok")])
    client, _, _ = client_factory(provider)
    admin = auth_headers(register_user(client, "admin"))
    normal = auth_headers(register_user(client, "normal-user"))
    response = client.post(
        "/v1/chat/completions",
        headers=normal,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert response.status_code == 200
    session_id = response.json()["x_relay"]["session_id"]
    services = client.app.state.services
    with services.database.engine.begin() as conn:
        conn.execute(
            update(SESSIONS)
            .where(SESSIONS.c.id == session_id)
            .values(updated_at=utc_now_ms() - 8 * 86_400_000)
        )
    assert services.maintenance.maintain_sessions()["archived"] == 1
    with services.database.engine.connect() as conn:
        archived_at = conn.execute(
            select(ARCHIVED_SESSIONS.c.archived_at).where(ARCHIVED_SESSIONS.c.id == session_id)
        ).scalar_one()

    before = client.post(
        "/v1/admin/sessions/archived/cleanup",
        headers=admin,
        json={"archivedBefore": archived_at - 1, "limit": 10, "dryRun": True},
    )
    assert before.status_code == 200 and before.json()["matched"] == 0
    exact = client.post(
        "/v1/admin/sessions/archived/cleanup",
        headers=admin,
        json={"archivedBefore": archived_at, "limit": 10, "dryRun": True},
    )
    assert exact.status_code == 200
    assert exact.json()["matched"] == 1 and exact.json()["deleted"] == 0
    too_large = client.post(
        "/v1/admin/sessions/archived/cleanup",
        headers=admin,
        json={"archivedBefore": archived_at, "limit": 1001},
    )
    assert too_large.status_code == 400
    deleted = client.post(
        "/v1/admin/sessions/archived/cleanup",
        headers=admin,
        json={"archivedBefore": archived_at, "limit": 10},
    )
    assert deleted.json()["deleted"] == 1


def test_audit_sanitizes_sensitive_fields(client_factory) -> None:
    client, _, _ = client_factory()
    token = register_user(client, "admin")
    services = client.app.state.services
    identity = services.auth.authenticate(token)
    services.audit.record(
        identity,
        "test.sanitize",
        "TEST",
        "subject-1",
        {
            "apiKey": "raw-key",
            "token": "raw-token",
            "password": "raw-password",
            "secret": "raw-secret",
            "nested": {"authorization": "Bearer raw", "safe": "ok"},
            "count": 2,
        },
    )
    response = client.get(
        "/v1/admin/audit",
        params={"action": "test.sanitize"},
        headers=auth_headers(token),
    )
    assert response.status_code == 200
    details = response.json()["items"][0]["details"]
    for key in ("apiKey", "token", "password", "secret"):
        assert details[key] == "[REDACTED]"
    assert details["nested"] == {"authorization": "[REDACTED]", "safe": "ok"}
    assert details["count"] == 2
    assert "raw-" not in response.text


def test_metrics_endpoint_exposes_required_metric_families(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[region_error(), upstream_response(content="ok")],
    )
    client, _, _ = client_factory(provider, relay_daily_model_check_interval_seconds=0)
    headers = auth_headers(register_user(client))
    chat = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert chat.status_code == 200
    probe = asyncio.run(client.app.state.services.maintenance.daily_model_check(provider))
    assert probe["status"] == "ok"
    metrics = client.get("/actuator/prometheus")
    assert metrics.status_code == 200
    body = metrics.text
    for family in (
        "relay_entry_requests_total",
        "relay_chat_requests_total",
        "relay_rate_limited_total",
        "relay_upstream_attempts_total",
        "relay_model_switches_total",
        "relay_upstream_queue_active",
        "relay_upstream_queue_rejected_total",
        "relay_model_health_probes_total",
    ):
        assert family in body, family
    assert 'relay_chat_requests_total{result="true"}' in body


def test_stream_without_upstream_usage_reports_quota_before_done(client_factory) -> None:
    stream_lines = [
        "data: "
        + json.dumps(
            {
                "id": "chunk-1",
                "model": "upstream-stream",
                "choices": [{"index": 0, "delta": {"content": "hello"}}],
            }
        ),
        "data: [DONE]",
    ]
    provider = FakeProvider(stream_queue=[stream_lines])
    client, _, _ = client_factory(provider)
    headers = auth_headers(register_user(client))
    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "stream": True, "messages": [{"role": "user", "content": "hi"}]},
    )
    assert response.status_code == 200
    events = [
        line[5:].strip()
        for line in response.text.splitlines()
        if line.startswith("data:")
    ]
    assert events[-1] == "[DONE]"
    final_chunk = json.loads(events[-2])
    assert final_chunk["choices"] == []
    assert final_chunk["x_relay"]["quota_used"] > 0
    assert final_chunk["x_relay"]["quota_limit"] == 1_000_000_000


def test_models_endpoint_uses_openai_list_envelope(client_factory) -> None:
    client, _, _ = client_factory()
    headers = auth_headers(register_user(client))
    response = client.get("/v1/models", headers=headers)
    assert response.status_code == 200
    payload = response.json()
    assert payload["object"] == "list"
    assert isinstance(payload["data"], list) and len(payload["data"]) == 2


def test_same_ip_limited_count_is_atomic_for_sqlite_threads(client_factory) -> None:
    client, _, _ = client_factory(relay_rate_limit_ip_rpm=5)
    services = client.app.state.services
    from concurrent.futures import ThreadPoolExecutor

    from starlette.requests import Request

    from app.auth import Identity

    identity = Identity(
        user_id="u",
        username="rate-user",
        role="USER",
        api_key_id="k",
        api_key_name="k",
        rate_limit_rpm=0,
    )

    def attempt(_: int) -> bool:
        request = Request(
            {
                "type": "http",
                "method": "GET",
                "path": "/v1/models",
                "headers": [],
                "client": ("198.51.100.77", 1234),
                "scheme": "http",
                "server": ("testserver", 80),
                "query_string": b"",
            }
        )
        try:
            services.rate_limiter.check_authenticated(request, identity)
            return True
        except Exception:
            return False

    with ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(attempt, range(20)))
    assert sum(results) == 5


def test_fresh_database_contains_all_required_tables(tmp_path) -> None:
    database = Database("sqlite:///" + (tmp_path / "fresh.db").as_posix())
    database.migrate()
    tables = set(inspect(database.engine).get_table_names())
    expected = {
        "schema_migrations",
        "users",
        "api_keys",
        "models",
        "sessions",
        "archived_sessions",
        "api_key_quotas",
        "model_switches",
        "management_audit",
        "relay_locks",
        "relay_rate_limit_events",
        "operational_events",
        "operational_metrics_daily",
        "relay_policies",
        "relay_scheduling_rules",
    }
    assert expected.issubset(tables)
    with database.engine.connect() as conn:
        versions = [row[0] for row in conn.execute(select(SCHEMA_MIGRATIONS.c.version))]
    assert versions == [
        "0001_initial",
        "0002_wp1_indexes",
        "0003_wp1_health_probe_timestamp",
        "0004_wp1_operations_metrics",
        "0005_wp3_policies_scheduling",
        "0006_wp4_governance",
            "0007_wp5_calibration",
    ]
    database.dispose()


def test_old_0001_database_upgrades_indexes_without_data_loss(tmp_path) -> None:
    path = tmp_path / "old.db"
    url = "sqlite:///" + path.as_posix()
    engine = create_engine(url)
    METADATA.create_all(engine)
    with engine.begin() as conn:
        for index_name in (
            "idx_archived_sessions_user",
            "idx_archived_sessions_expires",
            "idx_archived_sessions_archived_at",
            "idx_management_audit_time",
            "idx_management_audit_actor",
            "idx_management_audit_action",
            "idx_management_audit_target",
            "idx_relay_locks_expires",
        ):
            conn.execute(text(f"DROP INDEX IF EXISTS {index_name}"))
        conn.execute(
            text(
                "INSERT INTO schema_migrations(version, applied_at) VALUES ('0001_initial', 1)"
            )
        )
        conn.execute(
            text(
                "INSERT INTO users(id, username, email, password_hash, role, tenant_id, "
                "enabled, created_at) VALUES ('u1', 'legacy', 'legacy@example.test', "
                "'hash', 'USER', 'default', 1, 1)"
            )
        )
    engine.dispose()

    database = Database(url)
    database.migrate()
    database.migrate()  # 二次启动不应重复执行或报错
    with database.engine.connect() as conn:
        versions = [row[0] for row in conn.execute(select(SCHEMA_MIGRATIONS.c.version))]
        username = conn.execute(text("SELECT username FROM users WHERE id='u1'")).scalar_one()
    assert versions == [
        "0001_initial",
        "0002_wp1_indexes",
        "0003_wp1_health_probe_timestamp",
        "0004_wp1_operations_metrics",
        "0005_wp3_policies_scheduling",
        "0006_wp4_governance",
            "0007_wp5_calibration",
    ]
    assert username == "legacy"
    index_names = {
        index["name"] for index in inspect(database.engine).get_indexes("management_audit")
    }
    assert {"idx_management_audit_time", "idx_management_audit_action"}.issubset(index_names)
    database.dispose()

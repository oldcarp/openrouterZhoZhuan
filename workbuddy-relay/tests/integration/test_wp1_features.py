from __future__ import annotations

import asyncio

from sqlalchemy import update

from app.db import SESSIONS, utc_now_ms
from tests.conftest import (
    FakeProvider,
    auth_headers,
    refresh_model,
    register_user,
    upstream_response,
)


def _age_session(services, session_id: str, days: int = 8) -> None:
    old = utc_now_ms() - days * 86_400_000
    with services.database.engine.begin() as conn:
        conn.execute(
            update(SESSIONS).where(SESSIONS.c.id == session_id).values(updated_at=old)
        )


def test_management_actions_write_filterable_audit_and_require_admin(client_factory) -> None:
    client, _, _ = client_factory()
    admin_token = register_user(client, "admin")
    normal_token = register_user(client, "normal-user")
    admin_headers = auth_headers(admin_token)
    normal_headers = auth_headers(normal_token)

    disabled = client.post(
        "/v1/admin/models/disable",
        headers=admin_headers,
        json={"modelId": "z-ai/glm-5.3:free"},
    )
    assert disabled.status_code == 200
    created = client.post(
        "/v1/auth/keys",
        headers=normal_headers,
        json={"name": "audited-key", "rateLimitRpm": 5},
    )
    assert created.status_code == 200

    assert client.get("/v1/admin/audit", headers=normal_headers).status_code == 403
    audit = client.get(
        "/v1/admin/audit",
        params={"action": "model.disable", "targetType": "MODEL"},
        headers=admin_headers,
    )
    assert audit.status_code == 200
    payload = audit.json()
    assert payload["totalElements"] == 1
    item = payload["items"][0]
    assert item["targetId"] == "z-ai/glm-5.3:free"
    assert item["details"] == {"enabled": False}
    assert item["actorApiKeyId"]

    key_audit = client.get(
        "/v1/admin/audit",
        params={"action": "api_key.create"},
        headers=admin_headers,
    )
    assert key_audit.status_code == 200
    key_item = key_audit.json()["items"][0]
    assert key_item["targetId"] == created.json()["apiKeyId"]
    assert key_item["details"]["name"] == "audited-key"
    assert "apiKey" not in key_item["details"]


def test_session_archive_visibility_restore_continuation_and_cleanup(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            upstream_response(content="first-answer"),
            upstream_response(content="continued-answer"),
        ]
    )
    client, _, _ = client_factory(provider)
    admin_token = register_user(client, "admin")
    normal_token = register_user(client, "session-user")
    admin_headers = auth_headers(admin_token)
    normal_headers = auth_headers(normal_token)

    response = client.post(
        "/v1/chat/completions",
        headers=normal_headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert response.status_code == 200, response.text
    session_id = response.json()["x_relay"]["session_id"]
    services = client.app.state.services
    _age_session(services, session_id)

    maintained = services.maintenance.maintain_sessions()
    assert maintained["archived"] == 1
    assert maintained["status"] == "ok"

    visible = client.get(f"/v1/sessions/{session_id}", headers=normal_headers)
    assert visible.status_code == 200
    assert visible.json()["status"] == "archived"
    assert visible.json()["messages"][0]["content"] == "hello"
    listed = client.get("/v1/sessions", headers=normal_headers)
    assert any(item["id"] == session_id for item in listed.json())
    assert client.get("/v1/admin/sessions/archived", headers=normal_headers).status_code == 403

    archived_list = client.get(
        "/v1/admin/sessions/archived",
        params={"userId": visible.json()["userId"]},
        headers=admin_headers,
    )
    assert archived_list.status_code == 200
    assert archived_list.json()["totalElements"] == 1
    assert archived_list.json()["items"][0]["id"] == session_id
    stats = client.get("/v1/admin/sessions/archived/stats", headers=admin_headers)
    assert stats.status_code == 200
    assert stats.json()["archivedSessions"] == 1
    assert stats.json()["archivedTotalMessages"] == 2

    restored = client.post(
        f"/v1/admin/sessions/archived/{session_id}/restore",
        headers=admin_headers,
    )
    assert restored.status_code == 200
    assert restored.json()["status"] == "active"
    assert restored.json()["archivedAt"] is None

    _age_session(services, session_id)
    assert services.maintenance.maintain_sessions()["archived"] == 1
    continued = client.post(
        "/v1/chat/completions",
        headers=normal_headers,
        json={
            "model": "auto",
            "session_id": session_id,
            "messages": [{"role": "user", "content": "again"}],
        },
    )
    assert continued.status_code == 200, continued.text
    resumed = client.get(f"/v1/sessions/{session_id}", headers=normal_headers).json()
    assert resumed["status"] == "active"
    assert resumed["messageCount"] == 4
    assert resumed["messages"][-1]["content"] == "continued-answer"
    assert client.get(
        "/v1/admin/sessions/archived", headers=admin_headers
    ).json()["totalElements"] == 0

    _age_session(services, session_id)
    assert services.maintenance.maintain_sessions()["archived"] == 1
    future = utc_now_ms() + 86_400_000
    dry_run = client.post(
        "/v1/admin/sessions/archived/cleanup",
        headers=admin_headers,
        json={"archivedBefore": future, "limit": 10, "dryRun": True},
    )
    assert dry_run.status_code == 200
    assert dry_run.json()["matched"] == 1
    assert dry_run.json()["deleted"] == 0
    cleaned = client.post(
        "/v1/admin/sessions/archived/cleanup",
        headers=admin_headers,
        json={"archivedBefore": future, "limit": 10},
    )
    assert cleaned.status_code == 200
    assert cleaned.json()["deleted"] == 1
    cleanup_audit = client.get(
        "/v1/admin/audit",
        params={"action": "session.archive.cleanup"},
        headers=admin_headers,
    )
    assert cleanup_audit.json()["totalElements"] == 1


def test_daily_model_check_lease_spacing_three_attempts_and_majority(
    client_factory, monkeypatch
) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("z-ai/alpha:free"),
            refresh_model("z-ai/beta:free"),
        ],
        probe_results=[True, True, False, False, True, False],
    )
    slept: list[float] = []

    async def fake_sleep(delay: float) -> None:
        slept.append(delay)

    monkeypatch.setattr("app.maintenance.asyncio.sleep", fake_sleep)
    client, _, _ = client_factory(provider, relay_daily_model_check_interval_seconds=3)
    admin_token = register_user(client, "admin")
    headers = auth_headers(admin_token)
    services = client.app.state.services

    busy = services.locks.try_acquire("job:model-daily-check", 5000)
    assert busy is not None
    skipped = asyncio.run(services.maintenance.daily_model_check(provider))
    assert skipped["status"] == "skipped"
    assert provider.probe_calls == []
    services.locks.release(busy.lock_key, busy.owner_id)

    result = asyncio.run(services.maintenance.daily_model_check(provider))
    assert result["status"] == "ok"
    assert result["models"] == 2
    assert result["available"] == 1
    assert result["unavailable"] == 1
    assert result["probes"] == 6
    assert result["requiredSuccesses"] == 2
    assert slept == [3, 3, 3, 3, 3]
    assert sorted(provider.probe_calls) == [
        "z-ai/alpha:free",
        "z-ai/alpha:free",
        "z-ai/alpha:free",
        "z-ai/beta:free",
        "z-ai/beta:free",
        "z-ai/beta:free",
    ]
    # alpha 2/3 成功 → 当日可用；beta 1/3 成功 → 当日不可用
    alpha = services.models.find("z-ai/alpha:free")
    beta = services.models.find("z-ai/beta:free")
    assert alpha is not None and alpha["china_available"] is True and alpha["health_score"] == 100.0
    assert alpha["last_probed_at"] is not None
    assert beta is not None and beta["china_available"] is False and beta["health_score"] == 0.0
    assert client.get("/v1/models", headers=headers).json()["data"][0]["id"] == "z-ai/alpha:free"
    final_lease = services.locks.try_acquire("job:model-daily-check", 5000)
    assert final_lease is not None
    services.locks.release(final_lease.lock_key, final_lease.owner_id)


def test_daily_model_availability_survives_catalog_refresh(client_factory) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("z-ai/glm-5.3:free"),
            refresh_model("vendor/new:free"),
        ],
        probe_results=[True, True, True, True, True, True],
    )
    client, _, _ = client_factory(provider, relay_daily_model_check_interval_seconds=0)
    headers = auth_headers(register_user(client))
    assert client.post("/v1/models/refresh", headers=headers).status_code == 200
    services = client.app.state.services
    # 未知厂商模型初始不在可用集合中，等待每日判定
    assert services.models.find("vendor/new:free")["china_available"] is False
    listed = {item["id"] for item in client.get("/v1/models", headers=headers).json()["data"]}
    assert listed == {"z-ai/glm-5.3:free"}

    first = asyncio.run(services.maintenance.daily_model_check(provider))
    assert first["status"] == "ok" and first["available"] == 2
    assert services.models.find("vendor/new:free")["china_available"] is True
    listed = {item["id"] for item in client.get("/v1/models", headers=headers).json()["data"]}
    assert listed == {"z-ai/glm-5.3:free", "vendor/new:free"}
    # 手动目录刷新保留当日动态可用性
    assert client.post("/v1/models/refresh", headers=headers).status_code == 200
    assert services.models.find("vendor/new:free")["china_available"] is True

    provider.probe_results = [True, True, True, True, False, False]
    second = asyncio.run(services.maintenance.daily_model_check(provider))
    assert second["status"] == "ok" and second["available"] == 1
    assert services.models.find("vendor/new:free")["china_available"] is False
    listed = {item["id"] for item in client.get("/v1/models", headers=headers).json()["data"]}
    assert listed == {"z-ai/glm-5.3:free"}


def test_seconds_until_next_midnight_is_within_one_day() -> None:
    from app.main import _seconds_until_next_midnight

    delay = _seconds_until_next_midnight("Asia/Shanghai")
    assert 0 < delay <= 86_400

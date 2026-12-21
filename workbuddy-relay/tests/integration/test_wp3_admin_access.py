from __future__ import annotations

from datetime import datetime
from zoneinfo import ZoneInfo

from sqlalchemy import text

from tests.conftest import (
    FakeProvider,
    auth_headers,
    refresh_model,
    upstream_response,
)


def _register(client, username: str) -> dict:
    response = client.post(
        "/v1/auth/register",
        json={
            "username": username,
            "email": f"{username}@example.test",
            "password": "password123",
        },
    )
    assert response.status_code == 200, response.text
    body = response.json()
    return {
        "token": body["apiKey"],
        "key_id": body["apiKeyId"],
        "user_id": body["userId"],
        "headers": auth_headers(body["apiKey"]),
    }


def test_admin_keys_routes_audit_and_auth(client_factory) -> None:
    client, _, _ = client_factory()
    admin = _register(client, "admin")
    alice = _register(client, "alice")
    admin_headers = admin["headers"]
    assert client.get("/v1/admin/keys").status_code == 401
    assert client.get("/v1/admin/keys", headers=alice["headers"]).status_code == 403
    assert client.post("/v1/admin/keys/missing/revoke", headers=admin_headers).status_code == 404
    assert client.get("/v1/admin/keys/missing", headers=admin_headers).status_code == 404

    created = client.post(
        "/v1/auth/keys",
        headers=alice["headers"],
        json={"name": "alice-second"},
    )
    assert created.status_code == 200, created.text
    second_key_id = created.json()["apiKeyId"]
    second_raw = created.json()["apiKey"]

    listed = client.get("/v1/admin/keys", headers=admin_headers)
    assert listed.status_code == 200, listed.text
    page = listed.json()
    assert page["page"] == 0 and page["size"] == 20
    assert page["totalElements"] == 3
    assert page["totalPages"] == 1
    assert len(page["items"]) == 3
    sample = page["items"][0]
    assert set(sample.keys()) == {
        "id",
        "userId",
        "prefix",
        "name",
        "enabled",
        "expired",
        "rateLimitRpm",
        "createdAt",
        "expiresAt",
        "lastUsedAt",
    }
    assert "key_hash" not in sample and "apiKey" not in sample

    filtered = client.get(f"/v1/admin/keys?userId={alice['user_id']}", headers=admin_headers).json()
    assert filtered["totalElements"] == 2
    assert all(item["userId"] == alice["user_id"] for item in filtered["items"])
    paged = client.get("/v1/admin/keys?page=0&size=2", headers=admin_headers).json()
    assert paged["size"] == 2 and len(paged["items"]) == 2
    assert paged["totalElements"] == 3 and paged["totalPages"] == 2
    page_two = client.get("/v1/admin/keys?page=1&size=2", headers=admin_headers).json()
    assert len(page_two["items"]) == 1

    detail = client.get(f"/v1/admin/keys/{second_key_id}", headers=admin_headers)
    assert detail.status_code == 200
    assert detail.json()["id"] == second_key_id
    assert detail.json()["userId"] == alice["user_id"]
    assert detail.json()["name"] == "alice-second"
    assert detail.json()["enabled"] is True
    assert detail.json()["expired"] is False
    assert detail.json()["rateLimitRpm"] == 0

    future_ms = int(datetime(2030, 1, 1, tzinfo=ZoneInfo("Asia/Shanghai")).timestamp() * 1000)
    expiry = client.put(
        f"/v1/admin/keys/{second_key_id}/expiry",
        headers=admin_headers,
        json={"expiresAt": future_ms},
    )
    assert expiry.status_code == 200, expiry.text
    assert expiry.json()["expiresAt"] == future_ms
    assert expiry.json()["expired"] is False

    iso_expiry = client.put(
        f"/v1/admin/keys/{second_key_id}/expiry",
        headers=admin_headers,
        json={"expiresAt": "2031-01-01T08:00:00"},
    )
    assert iso_expiry.status_code == 200
    assert iso_expiry.json()["expiresAt"] == int(
        datetime(2031, 1, 1, 8, 0, tzinfo=ZoneInfo("Asia/Shanghai")).timestamp() * 1000
    )

    past_expiry = client.put(
        f"/v1/admin/keys/{second_key_id}/expiry",
        headers=admin_headers,
        json={"expiresAt": 1},
    )
    assert past_expiry.status_code == 200
    assert past_expiry.json()["expired"] is True
    assert client.get("/v1/models", headers=auth_headers(second_raw)).status_code == 401

    cleared = client.put(
        f"/v1/admin/keys/{second_key_id}/expiry",
        headers=admin_headers,
        json={"expiresAt": None},
    )
    assert cleared.status_code == 200
    assert cleared.json()["expiresAt"] is None and cleared.json()["expired"] is False
    assert client.get("/v1/models", headers=auth_headers(second_raw)).status_code == 200
    bad_expiry = client.put(
        f"/v1/admin/keys/{second_key_id}/expiry",
        headers=admin_headers,
        json={"expiresAt": "not-a-date"},
    )
    assert bad_expiry.status_code == 400

    rate = client.put(
        f"/v1/admin/keys/{second_key_id}/rate-limit",
        headers=admin_headers,
        json={"rateLimitRpm": 15},
    )
    assert rate.status_code == 200, rate.text
    assert rate.json()["rateLimitRpm"] == 15
    for invalid in (-1, 100_001, None, "abc", True):
        bad = client.put(
            f"/v1/admin/keys/{second_key_id}/rate-limit",
            headers=admin_headers,
            json={"rateLimitRpm": invalid},
        )
        assert bad.status_code == 400, (invalid, bad.status_code, bad.text)

    revoked = client.post(f"/v1/admin/keys/{second_key_id}/revoke", headers=admin_headers)
    assert revoked.status_code == 200
    assert revoked.json()["enabled"] is False
    assert client.get("/v1/models", headers=auth_headers(second_raw)).status_code == 401
    enabled = client.post(f"/v1/admin/keys/{second_key_id}/enable", headers=admin_headers)
    assert enabled.status_code == 200
    assert enabled.json()["enabled"] is True
    assert client.get("/v1/models", headers=auth_headers(second_raw)).status_code == 200

    audit_expectations = {
        "api_key.revoke": {"userId": alice["user_id"], "enabled": False},
        "api_key.enable": {"userId": alice["user_id"], "enabled": True},
        "api_key.rate_limit.update": {"userId": alice["user_id"], "rateLimitRpm": 15},
        "api_key.expiry.update": {"userId": alice["user_id"], "expiresAt": None},
    }
    for action, expected in audit_expectations.items():
        response = client.get(
            "/v1/admin/audit", headers=admin_headers, params={"action": action, "size": 10}
        )
        body = response.json()
        assert body["totalElements"] >= 1, action
        matched = [item for item in body["items"] if item["targetId"] == second_key_id]
        assert matched, action
        for key, value in expected.items():
            assert matched[0]["details"].get(key) == value


def test_admin_quotas_and_tenant_routes_audit_and_validation(client_factory) -> None:
    provider = FakeProvider(
        models=[refresh_model("z-ai/m1:free")],
        chat_queue=[upstream_response("ok") for _ in range(3)],
    )
    client, _, _ = client_factory(provider)
    admin = _register(client, "admin")
    alice = _register(client, "alice")
    admin_headers = admin["headers"]
    assert client.post("/v1/models/refresh", headers=admin_headers).status_code == 200

    assert client.get(f"/v1/admin/quotas/{alice['key_id']}").status_code == 401
    assert (
        client.get(f"/v1/admin/quotas/{alice['key_id']}", headers=alice["headers"]).status_code
        == 403
    )
    assert client.get("/v1/admin/quotas/missing", headers=admin_headers).status_code == 404
    assert (
        client.put(
            "/v1/admin/quotas/missing",
            headers=admin_headers,
            json={"dailyTokenLimit": 100},
        ).status_code
        == 404
    )

    for _ in range(2):
        chat = client.post(
            "/v1/chat/completions",
            headers=alice["headers"],
            json={
                "model": "z-ai/m1:free",
                "messages": [{"role": "user", "content": "hi"}],
            },
        )
        assert chat.status_code == 200, chat.text

    snapshot = client.get(f"/v1/admin/quotas/{alice['key_id']}", headers=admin_headers)
    assert snapshot.status_code == 200, snapshot.text
    body = snapshot.json()
    assert body["apiKeyId"] == alice["key_id"]
    assert body["dailyTokenLimit"] == 1_000_000_000
    assert body["requestWindowLimit"] == 0
    assert body["schedulingPriorityLimit"] == 99
    assert body["schedulingWeight"] == 1.0
    assert body["totalUsedTokens"] == 16
    assert body["totalRequests"] == 2
    assert body["items"] == [
        {
            "modelId": "z-ai/m1:free",
            "usedTokens": 16,
            "tokenLimit": 1_000_000_000,
            "requestWindowUsed": 2,
            "requestWindowLimit": 0,
        }
    ]

    adjusted = client.put(
        f"/v1/admin/quotas/{alice['key_id']}",
        headers=admin_headers,
        json={"dailyTokenLimit": 100, "requestWindowLimit": 5},
    )
    assert adjusted.status_code == 200, adjusted.text
    adjusted_body = adjusted.json()
    assert adjusted_body["dailyTokenLimit"] == 100
    assert adjusted_body["requestWindowLimit"] == 5
    assert adjusted_body["totalUsedTokens"] == 16
    effective = client.get(
        f"/v1/admin/policies/effective/{alice['key_id']}", headers=admin_headers
    ).json()
    assert effective["dailyTokenLimit"] == 100
    assert effective["requestWindowLimit"] == 5
    quota_policy = client.get(
        f"/v1/admin/policies/API_KEY/{alice['key_id']}", headers=admin_headers
    )
    assert quota_policy.status_code == 200
    assert quota_policy.json()["dailyTokenLimit"] == 100

    reset = client.put(
        f"/v1/admin/quotas/{alice['key_id']}",
        headers=admin_headers,
        json={"resetToday": True},
    )
    assert reset.status_code == 200, reset.text
    reset_body = reset.json()
    assert reset_body["totalUsedTokens"] == 0
    assert reset_body["totalRequests"] == 0
    assert reset_body["items"] == []
    assert reset_body["dailyTokenLimit"] == 100

    for payload, expected_status in (
        ({}, 400),
        ({"dailyTokenLimit": -1}, 400),
        ({"requestWindowLimit": -5}, 400),
        ({"dailyTokenLimit": True}, 400),
        ({"resetToday": "yes"}, 400),
        ({"resetToday": False}, 400),
    ):
        response = client.put(
            f"/v1/admin/quotas/{alice['key_id']}", headers=admin_headers, json=payload
        )
        assert response.status_code == expected_status, (payload, response.text)

    adjust_audit = client.get(
        "/v1/admin/audit",
        headers=admin_headers,
        params={"action": "quota.adjust", "size": 10},
    ).json()
    assert adjust_audit["totalElements"] >= 1
    assert adjust_audit["items"][0]["targetId"] == alice["key_id"]
    assert adjust_audit["items"][0]["details"]["dailyTokenLimit"] == 100
    assert adjust_audit["items"][0]["details"]["requestWindowLimit"] == 5
    reset_audit = client.get(
        "/v1/admin/audit",
        headers=admin_headers,
        params={"action": "quota.adjust.reset", "size": 10},
    ).json()
    assert reset_audit["totalElements"] >= 1
    assert reset_audit["items"][0]["details"]["resetToday"] is True
    assert reset_audit["items"][0]["details"]["totalUsedTokens"] == 0

    # 租户分配与策略继承
    tenant_policy = client.put(
        "/v1/admin/policies/TENANT/tenant-x",
        headers=admin_headers,
        json={"dailyTokenLimit": 77, "schedulingPriorityLimit": 3},
    )
    assert tenant_policy.status_code == 200
    assert (
        client.put(
            f"/v1/admin/users/{alice['user_id']}/tenant",
            headers=alice["headers"],
            json={"tenantId": "tenant-x"},
        ).status_code
        == 403
    )
    assert (
        client.put(
            f"/v1/admin/users/{alice['user_id']}/tenant",
            headers=admin_headers,
            json={"tenantId": "bad tenant!"},
        ).status_code
        == 400
    )
    assert (
        client.put(
            "/v1/admin/users/missing/tenant",
            headers=admin_headers,
            json={"tenantId": "tenant-x"},
        ).status_code
        == 404
    )
    assigned = client.put(
        f"/v1/admin/users/{alice['user_id']}/tenant",
        headers=admin_headers,
        json={"tenantId": "tenant-x"},
    )
    assert assigned.status_code == 200, assigned.text
    assert assigned.json() == {"user_id": alice["user_id"], "tenant_id": "tenant-x"}
    effective_after = client.get(
        f"/v1/admin/policies/effective/{alice['key_id']}", headers=admin_headers
    ).json()
    assert effective_after["dailyTokenLimit"] == 100  # API_KEY 级覆盖优先于 TENANT
    client.delete(f"/v1/admin/policies/API_KEY/{alice['key_id']}", headers=admin_headers)
    effective_tenant = client.get(
        f"/v1/admin/policies/effective/{alice['key_id']}", headers=admin_headers
    ).json()
    assert effective_tenant["dailyTokenLimit"] == 77
    assert effective_tenant["schedulingPriorityLimit"] == 3
    tenant_audit = client.get(
        "/v1/admin/audit",
        headers=admin_headers,
        params={"action": "user.tenant.update", "size": 10},
    ).json()
    assert tenant_audit["totalElements"] >= 1
    assert tenant_audit["items"][0]["targetType"] == "USER"
    assert tenant_audit["items"][0]["targetId"] == alice["user_id"]
    assert tenant_audit["items"][0]["details"]["tenantId"] == "tenant-x"
    services = client.app.state.services
    with services.database.engine.connect() as conn:
        tenant = conn.execute(
            text("SELECT tenant_id FROM users WHERE id = :id"), {"id": alice["user_id"]}
        ).scalar()
    assert tenant == "tenant-x"

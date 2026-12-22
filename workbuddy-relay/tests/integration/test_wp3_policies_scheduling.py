from __future__ import annotations

from app import scheduling
from app.provider.openrouter import UpstreamError
from tests.conftest import (
    FakeProvider,
    auth_headers,
    refresh_model,
    register_user,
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
        "headers": {"Authorization": f"Bearer {body['apiKey']}"},
    }


def test_policy_crud_inheritance_and_audit(client_factory) -> None:
    client, _, _ = client_factory(
        relay_quota_default_daily_token_limit=1000,
        relay_policy_default_scheduling_priority=99,
        relay_policy_default_scheduling_weight=1.0,
    )
    admin = register_user(client, "admin")
    admin_headers = auth_headers(admin)
    alice = _register(client, "alice")
    normal_headers = alice["headers"]

    assert client.get("/v1/admin/policies").status_code == 401
    assert client.get("/v1/admin/policies", headers=normal_headers).status_code == 403
    assert client.get("/v1/admin/policies", headers=admin_headers).json() == []

    # 默认有效策略来自 Settings 默认值
    effective = client.get(
        f"/v1/admin/policies/effective/{alice['key_id']}", headers=admin_headers
    )
    assert effective.status_code == 200
    assert effective.json() == {
        "apiKeyId": alice["key_id"],
        "dailyTokenLimit": 1000,
        "requestWindowLimit": 0,
        "schedulingPriorityLimit": 99,
        "schedulingWeight": 1.0,
    }

    # DEFAULT → TENANT → USER → API_KEY 逐级覆盖
    default_policy = client.put(
        "/v1/admin/policies/DEFAULT/*",
        headers=admin_headers,
        json={"dailyTokenLimit": 2000, "schedulingWeight": 2.0},
    )
    assert default_policy.status_code == 200, default_policy.text
    assert default_policy.json()["id"] == "DEFAULT:*"
    assert default_policy.json()["scopeId"] == "*"
    assert default_policy.json()["enabled"] is True
    assert default_policy.json()["createdAt"]

    tenant_policy = client.put(
        "/v1/admin/policies/TENANT/default",
        headers=admin_headers,
        json={"dailyTokenLimit": 500, "requestWindowLimit": 3},
    )
    assert tenant_policy.status_code == 200
    user_policy = client.put(
        f"/v1/admin/policies/USER/{alice['user_id']}",
        headers=admin_headers,
        json={
            "dailyTokenLimit": 300,
            "schedulingPriorityLimit": 1,
            "schedulingWeight": 1.5,
        },
    )
    assert user_policy.status_code == 200
    key_policy = client.put(
        f"/v1/admin/policies/API_KEY/{alice['key_id']}",
        headers=admin_headers,
        json={"schedulingWeight": 3.0, "requestWindowLimit": 5},
    )
    assert key_policy.status_code == 200
    effective = client.get(
        f"/v1/admin/policies/effective/{alice['key_id']}", headers=admin_headers
    ).json()
    assert effective["dailyTokenLimit"] == 300
    assert effective["requestWindowLimit"] == 5
    assert effective["schedulingPriorityLimit"] == 1
    assert effective["schedulingWeight"] == 3.0

    # 禁用 USER 策略后该项回落到 TENANT/DEFAULT 的值
    disabled = client.put(
        f"/v1/admin/policies/USER/{alice['user_id']}",
        headers=admin_headers,
        json={
            "dailyTokenLimit": 300,
            "schedulingPriorityLimit": 1,
            "schedulingWeight": 1.5,
            "enabled": False,
        },
    )
    assert disabled.status_code == 200
    assert disabled.json()["enabled"] is False
    effective = client.get(
        f"/v1/admin/policies/effective/{alice['key_id']}", headers=admin_headers
    ).json()
    assert effective["dailyTokenLimit"] == 500
    assert effective["requestWindowLimit"] == 5
    assert effective["schedulingPriorityLimit"] == 99
    assert effective["schedulingWeight"] == 3.0

    # 单个查询 / 删除 / 404
    got = client.get(f"/v1/admin/policies/USER/{alice['user_id']}", headers=admin_headers)
    assert got.status_code == 200 and got.json()["enabled"] is False
    missing = client.get("/v1/admin/policies/USER/nobody", headers=admin_headers)
    assert missing.status_code == 404
    deleted = client.delete(f"/v1/admin/policies/USER/{alice['user_id']}", headers=admin_headers)
    assert deleted.status_code == 200
    assert deleted.json() == {
        "deleted": True,
        "scope_type": "USER",
        "scope_id": alice["user_id"],
    }
    assert (
        client.get(f"/v1/admin/policies/USER/{alice['user_id']}", headers=admin_headers).status_code
        == 404
    )
    again_delete = client.delete(
        f"/v1/admin/policies/USER/{alice['user_id']}", headers=admin_headers
    )
    assert again_delete.status_code == 404
    missing_key = client.get("/v1/admin/policies/effective/missing-key", headers=admin_headers)
    assert missing_key.status_code == 404

    # 参数校验
    assert client.get("/v1/admin/policies/WRONG/x", headers=admin_headers).status_code == 400
    assert client.put(
        "/v1/admin/policies/USER/bad id!", headers=admin_headers, json={"dailyTokenLimit": 1}
    ).status_code == 400
    assert client.put(
        "/v1/admin/policies/USER/bob", headers=admin_headers, json={"dailyTokenLimit": -1}
    ).status_code == 400
    assert client.put(
        f"/v1/admin/policies/API_KEY/{alice['key_id']}",
        headers=admin_headers,
        json={"schedulingPriorityLimit": 100},
    ).status_code == 400
    assert client.put(
        "/v1/admin/policies/USER/bob", headers=admin_headers, json={"schedulingWeight": 0.05}
    ).status_code == 400

    # 审计写入
    upsert_audit = client.get(
        "/v1/admin/audit?action=policy.upsert&size=50", headers=admin_headers
    ).json()
    assert upsert_audit["totalElements"] >= 5
    delete_audit = client.get(
        "/v1/admin/audit?action=policy.delete&size=10", headers=admin_headers
    ).json()
    assert delete_audit["totalElements"] == 1


def test_policy_daily_and_request_window_limits_enforced(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            upstream_response(content="one"),
            upstream_response(content="two"),
        ]
    )
    client, _, _ = client_factory(provider)
    me = _register(client, "admin")
    headers = me["headers"]

    # 日额度 20 tokens：单条约 8 tokens，估计 9 tokens，第 3 次被拒
    applied = client.put(
        f"/v1/admin/policies/API_KEY/{me['key_id']}",
        headers=headers,
        json={"dailyTokenLimit": 20},
    )
    assert applied.status_code == 200
    for _ in range(2):
        response = client.post(
            "/v1/chat/completions",
            headers=headers,
            json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
        )
        assert response.status_code == 200, response.text
    blocked = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert blocked.status_code == 429
    assert blocked.json()["code"] == "rate_limited"
    assert len(provider.chat_calls) == 2

    # 请求窗口限制：requestWindowLimit=2，已用 2 次；放开日额度后仍按窗口拒绝
    client.put(
        f"/v1/admin/policies/API_KEY/{me['key_id']}",
        headers=headers,
        json={"dailyTokenLimit": 0, "requestWindowLimit": 2},
    )
    blocked_window = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert blocked_window.status_code == 429
    assert len(provider.chat_calls) == 2


def test_scheduling_rules_crud_canary_resolve_and_permissions(client_factory) -> None:
    client, _, _ = client_factory()
    admin = register_user(client, "admin")
    admin_headers = auth_headers(admin)
    normal = register_user(client, "normal-user")

    assert client.get("/v1/admin/scheduling/rules").status_code == 401
    assert client.get(
        "/v1/admin/scheduling/rules", headers=auth_headers(normal)
    ).status_code == 403

    rules = client.get("/v1/admin/scheduling/rules", headers=admin_headers).json()
    assert [rule["name"] for rule in rules] == [
        "quota_usage",
        "health",
        "priority",
        "context_fit",
        "model_cost",
        "traffic_performance",
        "request_type",
    ]
    assert [rule["defaultWeight"] for rule in rules] == [1.0, 2.0, 0.5, 1.5, 1.5, 1.0, 1.0]
    assert all(rule["overridden"] is False for rule in rules)
    assert all(rule["enabled"] is True and rule["canaryPercent"] == 0 for rule in rules)

    single = client.get("/v1/admin/scheduling/rules/health", headers=admin_headers)
    assert single.status_code == 200
    assert single.json()["baseWeight"] == 2.0

    updated = client.put(
        "/v1/admin/scheduling/rules/health",
        headers=admin_headers,
        json={
            "baseWeight": 3.0,
            "canaryWeight": 0.5,
            "canaryPercent": 30,
            "description": "  健康权重灰度  ",
        },
    )
    assert updated.status_code == 200, updated.text
    saved = updated.json()
    assert saved["name"] == "health"
    assert saved["defaultWeight"] == 2.0
    assert saved["baseWeight"] == 3.0
    assert saved["canaryWeight"] == 0.5
    assert saved["canaryPercent"] == 30
    assert saved["enabled"] is True
    assert saved["overridden"] is True
    assert saved["description"] == "健康权重灰度"
    assert saved["createdAt"] and saved["updatedAt"]

    # 参数校验与 404
    assert client.put(
        "/v1/admin/scheduling/rules/health", headers=admin_headers, json={}
    ).status_code == 400
    assert client.put(
        "/v1/admin/scheduling/rules/health", headers=admin_headers, json={"baseWeight": 101}
    ).status_code == 400
    assert client.put(
        "/v1/admin/scheduling/rules/health",
        headers=admin_headers,
        json={"baseWeight": 1, "canaryPercent": 101},
    ).status_code == 400
    assert client.put(
        "/v1/admin/scheduling/rules/health",
        headers=admin_headers,
        json={"baseWeight": 1, "description": "x" * 256},
    ).status_code == 400
    assert client.get(
        "/v1/admin/scheduling/rules/unknown", headers=admin_headers
    ).status_code == 404
    assert client.put(
        "/v1/admin/scheduling/rules/unknown", headers=admin_headers, json={"baseWeight": 1}
    ).status_code == 404

    # 灰度解析：灰度桶 < canaryPercent*100 时应用 canaryWeight
    services = client.app.state.services
    context = scheduling.build_context(
        pool="text",
        api_key_id="preview",
        token_estimate=100,
        requested_priority=None,
        requested_weight=None,
        policy=services.policies.defaults(),
    )
    bucket = scheduling.canary_bucket(context)
    assert 0 <= bucket < 10_000
    services.rules.upsert_rule(
        "health", {"baseWeight": 3.0, "canaryWeight": 0.5, "canaryPercent": 100}
    )
    in_canary = services.rules.resolve("health", 2.0, context)
    assert in_canary["canaryApplied"] is True
    assert in_canary["effectiveWeight"] == 0.5
    services.rules.upsert_rule(
        "health",
        {"baseWeight": 3.0, "canaryWeight": 0.5, "canaryPercent": bucket // 100},
    )
    outside_canary = services.rules.resolve("health", 2.0, context)
    assert outside_canary["canaryApplied"] is False
    assert outside_canary["effectiveWeight"] == 3.0
    services.rules.upsert_rule("health", {"baseWeight": 3.0, "enabled": False})
    disabled = services.rules.resolve("health", 2.0, context)
    assert disabled["enabled"] is False
    assert disabled["effectiveWeight"] == 0.0

    reset = client.delete("/v1/admin/scheduling/rules/health", headers=admin_headers)
    assert reset.status_code == 200
    assert reset.json()["reset"] is True
    assert reset.json()["rule"]["overridden"] is False
    assert reset.json()["rule"]["baseWeight"] == 2.0
    assert (
        client.get("/v1/admin/scheduling/rules/health", headers=admin_headers).json()["overridden"]
        is False
    )

    upsert_audit = client.get(
        "/v1/admin/audit?action=scheduling_rule.upsert&size=10", headers=admin_headers
    ).json()
    assert upsert_audit["totalElements"] >= 1
    reset_audit = client.get(
        "/v1/admin/audit?action=scheduling_rule.reset&size=10", headers=admin_headers
    ).json()
    assert reset_audit["totalElements"] == 1


def test_scheduling_explain_matches_legacy_fields(client_factory) -> None:
    client, _, _ = client_factory()
    admin_headers = auth_headers(register_user(client, "admin"))
    normal_headers = auth_headers(register_user(client, "normal-user"))

    denied = client.get("/v1/admin/scheduling/explain", headers=normal_headers)
    assert denied.status_code == 403

    explained = client.get(
        "/v1/admin/scheduling/explain",
        headers=admin_headers,
        params={
            "pool": "text",
            "apiKeyId": "preview",
            "tokenEstimate": 100,
            "tools": "true",
            "maxOutputTokens": 50,
        },
    )
    assert explained.status_code == 200, explained.text
    data = explained.json()
    assert set(data) == {
        "pool",
        "apiKeyId",
        "tokenEstimate",
        "priorityLimit",
        "requestWeight",
        "requiredContextTokens",
        "requestType",
        "canaryBucket",
        "selectedModel",
        "candidateCount",
        "eligibleCount",
        "candidates",
    }
    assert data["pool"] == "text"
    assert data["apiKeyId"] == "preview"
    assert data["tokenEstimate"] == 100
    assert data["priorityLimit"] == 99
    assert data["requestWeight"] == 1.0
    assert data["requiredContextTokens"] == 150
    assert data["requestType"] == "TOOL_CALL"
    assert 0 <= data["canaryBucket"] < 10_000
    assert data["candidateCount"] == 2
    assert data["eligibleCount"] == 2
    assert data["selectedModel"] == data["candidates"][0]["modelId"]
    candidate = data["candidates"][0]
    assert set(candidate) == {
        "modelId",
        "eligible",
        "exclusionReason",
        "usedToday",
        "totalScore",
        "healthScore",
        "priority",
        "contextLength",
        "tools",
        "rules",
    }
    assert [rule["name"] for rule in candidate["rules"]] == [
        "quota_usage",
        "health",
        "priority",
        "context_fit",
        "model_cost",
        "traffic_performance",
        "request_type",
    ]
    for rule in candidate["rules"]:
        assert set(rule) == {
            "name",
            "enabled",
            "rawScore",
            "clampedScore",
            "baseWeight",
            "canaryWeight",
            "effectiveWeight",
            "canaryApplied",
            "contribution",
        }
        assert 0.0 <= rule["clampedScore"] <= 1.0
        assert abs(rule["contribution"] - rule["effectiveWeight"] * rule["clampedScore"]) < 1e-9
    assert abs(candidate["totalScore"] - sum(r["contribution"] for r in candidate["rules"])) < 1e-9

    # requestedPriority=0 收紧优先级上限 → priority=1 的模型被排除
    strict = client.get(
        "/v1/admin/scheduling/explain",
        headers=admin_headers,
        params={"pool": "text", "apiKeyId": "preview", "requestedPriority": 0},
    ).json()
    assert strict["priorityLimit"] == 0
    assert strict["eligibleCount"] == 1
    assert strict["selectedModel"] == "z-ai/glm-5.3:free"
    excluded = [c for c in strict["candidates"] if not c["eligible"]]
    assert len(excluded) == 1
    assert excluded[0]["exclusionReason"] == "priority_exceeded"
    assert excluded[0]["rules"] == []
    assert excluded[0]["totalScore"] == 0.0

    # 灰度权重 100% 生效时，priority 规则的贡献明显放大
    client.put(
        "/v1/admin/scheduling/rules/priority",
        headers=admin_headers,
        json={"baseWeight": 0.5, "canaryWeight": 50.0, "canaryPercent": 100},
    )
    canary = client.get(
        "/v1/admin/scheduling/explain",
        headers=admin_headers,
        params={"pool": "text", "apiKeyId": "preview"},
    ).json()
    latest = [c for c in canary["candidates"] if c["modelId"] == "~z-ai/glm-latest:free"][0]
    priority_rule = [r for r in latest["rules"] if r["name"] == "priority"][0]
    assert priority_rule["canaryApplied"] is True
    assert priority_rule["effectiveWeight"] == 50.0
    assert abs(priority_rule["contribution"] - 50.0 / 99.0) < 1e-9
    assert canary["selectedModel"] == "z-ai/glm-5.3:free"

    # 空模型池与参数校验
    empty_pool = client.get(
        "/v1/admin/scheduling/explain",
        headers=admin_headers,
        params={"pool": "vision"},
    ).json()
    assert empty_pool["candidateCount"] == 0
    assert empty_pool["eligibleCount"] == 0
    assert empty_pool["selectedModel"] is None
    for bad_params in (
        {"tokenEstimate": 0},
        {"tokenEstimate": 10_000_001},
        {"maxOutputTokens": -1},
        {"requestedWeight": "nan"},
        {"requestedWeight": "abc"},
    ):
        bad = client.get(
            "/v1/admin/scheduling/explain", headers=admin_headers, params=bad_params
        )
        assert bad.status_code == 400, bad_params


def test_runtime_scheduling_balances_usage_and_honors_priority(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            upstream_response(content="first"),
            upstream_response(content="second"),
            upstream_response(content="third"),
            UpstreamError(500, "upstream_error", "boom"),
            upstream_response(content="recovered"),
        ]
    )
    client, _, _ = client_factory(provider)
    me = _register(client, "admin")
    headers = me["headers"]

    def chat() -> object:
        return client.post(
            "/v1/chat/completions",
            headers=headers,
            json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
        )

    # 第 1 次选 glm-5.3；之后 quota_usage 规则让当日未使用的备用模型优先
    assert chat().status_code == 200
    assert chat().status_code == 200
    assert chat().status_code == 200
    assert [call[0] for call in provider.chat_calls[:3]] == [
        "z-ai/glm-5.3:free",
        "~z-ai/glm-latest:free",
        "z-ai/glm-5.3:free",
    ]

    # 策略收紧 priority 上限为 0：请求内 priority=1 的模型不再作为候选/备份
    applied = client.put(
        f"/v1/admin/policies/API_KEY/{me['key_id']}",
        headers=headers,
        json={"schedulingPriorityLimit": 0},
    )
    assert applied.status_code == 200
    failed = chat()
    assert failed.status_code == 503
    assert provider.chat_calls[3][0] == "z-ai/glm-5.3:free"

    # 删除策略后恢复默认优先级上限与负载均衡
    client.delete(f"/v1/admin/policies/API_KEY/{me['key_id']}", headers=headers)
    assert chat().status_code == 200
    assert provider.chat_calls[4][1]  # 新请求已发出


def test_long_context_tool_request_prefers_priority_model_not_barely_fitting(
    client_factory,
) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("~recursive/flint-latest:free", context_length=262_144),
            refresh_model("nvidia/nemotron-3.5-lightning:free", context_length=1_000_000),
        ]
    )
    client, _, _ = client_factory(provider)
    admin = auth_headers(register_user(client, "admin"))
    assert client.post("/v1/models/refresh", headers=admin).status_code == 200
    explained = client.get(
        "/v1/admin/scheduling/explain",
        headers=admin,
        params={
            "pool": "text",
            "tokenEstimate": 120_000,
            "tools": "true",
            "maxOutputTokens": 16_000,
        },
    )
    assert explained.status_code == 200, explained.text
    data = explained.json()
    assert data["selectedModel"] == "nvidia/nemotron-3.5-lightning:free"
    for candidate in data["candidates"]:
        fit = [r for r in candidate["rules"] if r["name"] == "context_fit"][0]
        assert fit["rawScore"] == 0.0


def test_long_tool_request_does_not_route_to_weak_high_priority_number_model(
    client_factory,
) -> None:
    provider = FakeProvider(
        models=[
            refresh_model("liquid/lfm-3-1.7b:free", context_length=262_144),
            refresh_model("nvidia/nemotron-3.5-lightning:free", context_length=1_000_000),
        ]
    )
    client, _, _ = client_factory(provider)
    admin = auth_headers(register_user(client, "admin"))
    assert client.post("/v1/models/refresh", headers=admin).status_code == 200
    services = client.app.state.services
    # 未知厂商模型手动置为可用，模拟线上当日探测结果
    services.models.update_health(
        "liquid/lfm-3-1.7b:free", 100.0, mark_probed=True, available=True
    )
    explained = client.get(
        "/v1/admin/scheduling/explain",
        headers=admin,
        params={
            "pool": "text",
            "tokenEstimate": 120_000,
            "tools": "true",
            "maxOutputTokens": 16_000,
        },
    )
    assert explained.status_code == 200, explained.text
    data = explained.json()
    assert data["selectedModel"] == "nvidia/nemotron-3.5-lightning:free"

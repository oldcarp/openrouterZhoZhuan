from __future__ import annotations

import json
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy import update

from app import scheduling
from app.db import CALIBRATION_EXPERIMENT_PLANS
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


def _chat(client, token: str, model: str = "z-ai/m1:free", stream: bool = False):
    return client.post(
        "/v1/chat/completions",
        headers=auth_headers(token),
        json={
            "model": model,
            "stream": stream,
            "messages": [{"role": "user", "content": "hi"}],
        },
    )


def _future_local(hours: int = 1) -> str:
    tz = ZoneInfo("Asia/Shanghai")
    return (
        (datetime.now(tz).replace(tzinfo=None) + timedelta(hours=hours))
        .replace(microsecond=0)
        .isoformat(timespec="seconds")
    )


def test_traffic_recording_capacity_endpoints_and_governance(client_factory) -> None:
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
                "id": "chunk-1",
                "choices": [],
                "usage": {"prompt_tokens": 4, "completion_tokens": 2, "total_tokens": 6},
            }
        ),
        "data: [DONE]",
    ]
    provider = FakeProvider(
        models=[
            refresh_model(
                "z-ai/m1:free",
                pricing={"prompt": "0.000001", "completion": "0.000002"},
            ),
            refresh_model("z-ai/m2:free"),
        ],
        chat_queue=[
            upstream_response("upstream-1"),
            UpstreamError(429, "rate_limited", "限流"),
            UpstreamError(429, "rate_limited", "限流"),
        ],
        stream_queue=[stream_lines],
    )
    client, _, _ = client_factory(provider, relay_traffic_min_samples=1)
    admin = register_user(client, "admin")
    headers = auth_headers(admin)
    refreshed = client.post("/v1/models/refresh", headers=headers)
    assert refreshed.status_code == 200, refreshed.text

    ok = _chat(client, admin, "z-ai/m1:free")
    assert ok.status_code == 200, ok.text
    failed = _chat(client, admin, "z-ai/m1:free")
    assert failed.status_code == 503, failed.text
    streamed = _chat(client, admin, "z-ai/m1:free", stream=True)
    assert streamed.status_code == 200, streamed.text
    assert "[DONE]" in streamed.text

    services = client.app.state.services
    profiles = services.traffic.profiles(7)
    profile = profiles["z-ai/m1:free"]
    assert profile.attempts == 4
    assert profile.successes == 2
    assert profile.failures == 2
    assert profile.rate_limited == 2
    assert profile.average_latency_millis >= 0.0
    hourly = services.traffic.hourly_traffic(7)
    assert sum(point.attempts for point in hourly) == 4
    assert sum(point.total_tokens for point in hourly) == 14
    assert sum(point.usage_samples for point in hourly) == 2
    assert abs(sum(point.total_cost_usd for point in hourly) - 0.000019) < 1e-9
    summaries = services.traffic.breakdown_summaries(7)
    by_type = {item["requestType"]: item for item in summaries}
    assert by_type["STANDARD"]["attempts"] == 3
    assert by_type["STANDARD"]["successes"] == 1
    assert by_type["STANDARD"]["rateLimited"] == 2
    assert by_type["STREAMING"]["attempts"] == 1

    # 调度 explain 使用真实流量画像（traffic_performance 不再是固定 0.5）
    explain = client.get(
        "/v1/admin/scheduling/explain",
        headers=headers,
        params={"pool": "text", "tokenEstimate": 10},
    )
    assert explain.status_code == 200, explain.text
    assert explain.json()["candidateCount"] >= 1
    m1_candidate = next(
        item for item in explain.json()["candidates"] if item["modelId"] == "z-ai/m1:free"
    )
    traffic_rule = next(
        rule for rule in m1_candidate["rules"] if rule["name"] == "traffic_performance"
    )
    assert traffic_rule["rawScore"] != 0.5
    assert traffic_rule["rawScore"] == services.traffic.traffic_score_for(
        "z-ai/m1:free", "text", "STANDARD"
    )

    assert client.get("/v1/admin/capacity/report").status_code == 401
    assert client.get("/v1/admin/capacity/report", headers=headers).status_code == 200
    report = client.get("/v1/admin/capacity/report?days=7", headers=headers).json()
    assert report["totalAttempts"] == 4
    assert report["successes"] == 2 and report["failures"] == 2
    assert report["rateLimited"] == 2
    assert report["totalTokens"] == 14
    assert report["totalQuotaRequests"] == 2
    assert report["averageTokensPerRequest"] == 7.0
    assert report["currentConcurrency"] == 4
    assert report["models"][0]["modelId"] == "z-ai/m1:free"
    assert report["models"][0]["trafficScore"] != 0.5
    assert client.get("/v1/admin/capacity/report?days=0", headers=headers).status_code == 400
    assert client.get("/v1/admin/capacity/report?days=91", headers=headers).status_code == 400

    forecast = client.get("/v1/admin/capacity/forecast?days=7&horizonDays=3", headers=headers)
    assert forecast.status_code == 200, forecast.text
    forecast_body = forecast.json()
    assert forecast_body["historyDays"] == 7 and forecast_body["horizonDays"] == 3
    assert len(forecast_body["dailyForecast"]) == 3
    assert forecast_body["historyAttempts"] == 4
    assert forecast_body["projectedAttempts"] >= 0
    assert forecast_body["concurrencyRisk"] in (
        "sufficient",
        "scale_up_recommended",
        "exceeds_configured_advice_limit",
    )
    assert forecast_body["breakdowns"]
    assert (
        client.get("/v1/admin/capacity/forecast?days=7&horizonDays=31", headers=headers).status_code
        == 400
    )

    hourly_report = client.get("/v1/admin/capacity/hourly?days=7&horizonHours=4", headers=headers)
    assert hourly_report.status_code == 200, hourly_report.text
    hourly_body = hourly_report.json()
    assert hourly_body["historyDays"] == 7 and hourly_body["horizonHours"] == 4
    assert hourly_body["totalAttempts"] == 4
    assert hourly_body["totalTokens"] == 14
    assert hourly_body["usageSamples"] == 2
    assert len(hourly_body["timeOfDayProfile"]) == 24
    assert len(hourly_body["hourlyForecast"]) == 4
    assert len(hourly_body["intervalCalibrations"]) == 3
    assert hourly_body["latencyP95Millis"] >= 0
    assert client.get("/v1/admin/capacity/hourly?days=31", headers=headers).status_code == 400

    calibration_report = client.get("/v1/admin/calibration/report?days=7", headers=headers)
    assert calibration_report.status_code == 200, calibration_report.text
    calibration_body = calibration_report.json()
    assert len(calibration_body["recommendations"]) == 10
    parameters = [item["parameter"] for item in calibration_body["recommendations"]]
    assert parameters[0] == "relay.upstream-concurrency.max-requests"
    assert "scheduling.traffic_performance.weight" in parameters
    assert parameters[-1] == "relay.governance.traffic-retention-days"
    assert calibration_body["operationalMetrics"]["upstreamAttempts"] >= 4
    assert calibration_body["governanceDatasetCount"] == 10
    assert client.get("/v1/admin/calibration/report?days=0", headers=headers).status_code == 400

    # 治理趋势接入容量预测，快照接入小时容量并参与 diff
    trends = client.get("/v1/admin/governance/trends?days=7", headers=headers)
    assert trends.status_code == 200, trends.text
    trend_body = trends.json()
    assert trend_body["capacityForecast"] is not None
    assert len(trend_body["capacityForecast"]["dailyForecast"]) == 7
    assert trend_body["retentionRecommendations"][0]["safetyNote"].startswith("变更前备份")

    first_snapshot = client.post("/v1/admin/governance/snapshots", headers=headers)
    assert first_snapshot.status_code == 200, first_snapshot.text
    first_id = first_snapshot.json()["id"]
    downloaded = client.get(f"/v1/admin/governance/snapshots/{first_id}/download", headers=headers)
    payload = json.loads(downloaded.content.decode("utf-8"))
    assert payload["hourlyCapacity"] is not None
    assert payload["hourlyCapacity"]["totalAttempts"] == 4

    # 追加流量后再建快照，验证 hourlyAttemptsDelta
    provider.chat_queue.append(upstream_response("upstream-after"))
    assert _chat(client, admin, "z-ai/m1:free").status_code == 200
    second = client.post("/v1/admin/governance/snapshots", headers=headers)
    second_id = second.json()["id"]
    diff = client.get(
        "/v1/admin/governance/snapshots/diff",
        headers=headers,
        params={"from": first_id, "to": second_id},
    )
    assert diff.status_code == 200, diff.text
    assert diff.json()["hourlyAttemptsDelta"] == 1


def test_calibration_experiment_observation_canary_and_review(client_factory) -> None:
    provider = FakeProvider(
        models=[refresh_model("z-ai/m1:free"), refresh_model("z-ai/m2:free")],
        chat_queue=[upstream_response("ok") for _ in range(40)],
    )
    client, _, _ = client_factory(provider, relay_traffic_min_samples=1)
    admin = _register(client, "admin")
    headers = admin["headers"]
    assert client.post("/v1/models/refresh", headers=headers).status_code == 200
    others = [_register(client, f"user-{index}") for index in range(8)]

    def _canary_bucket(key_id: str) -> int:
        return scheduling.canary_bucket(
            scheduling.SchedulingContext(
                pool="text",
                api_key_id=key_id,
                token_estimate=0,
                required_priority=0,
                request_weight=1.0,
                required_context_tokens=1,
                request_type="STANDARD",
            )
        )

    # 25% 灰度下固定 9 个 Key 有小概率全落同一组；补注册直到两组都有样本
    extra_index = 0
    while True:
        candidates_now = [admin, *others]
        has_treatment = any(_canary_bucket(k["key_id"]) < 2500 for k in candidates_now)
        has_control = any(_canary_bucket(k["key_id"]) >= 2500 for k in candidates_now)
        if has_treatment and has_control:
            break
        extra_index += 1
        others.append(_register(client, f"user-extra-{extra_index}"))

    # OBSERVATION 实验完整生命周期
    started = client.post(
        "/v1/admin/calibration/experiments",
        headers=headers,
        json={
            "mode": "OBSERVATION",
            "parameter": "relay.alert.minimum-samples",
            "candidateValue": 10,
            "durationMinutes": 60,
            "minSamples": 5,
            "stopWhenMinSamplesReached": True,
            "notes": "观察窗口",
        },
    )
    assert started.status_code == 200, started.text
    obs = started.json()
    obs_id = obs["id"]
    assert obs["status"] == "RUNNING" and obs["mode"] == "OBSERVATION"
    assert obs["canaryActive"] is False and obs["targetRule"] is None
    assert obs["metrics"]["observation"]["attempts"] == 0
    assert obs["guardrails"]["guardrailMinSamples"] == 5
    assert obs["guardrails"]["maxAbsoluteFailureRate"] == 0.2

    duplicate = client.post(
        "/v1/admin/calibration/experiments",
        headers=headers,
        json={
            "mode": "OBSERVATION",
            "parameter": "relay.alert.minimum-samples",
            "candidateValue": 10,
        },
    )
    assert duplicate.status_code == 409

    assert _chat(client, admin["token"], "z-ai/m1:free").status_code == 200
    detail = client.get(f"/v1/admin/calibration/experiments/{obs_id}", headers=headers).json()
    assert detail["metrics"]["observation"]["attempts"] == 1
    first_eval = client.post(
        f"/v1/admin/calibration/experiments/{obs_id}/evaluate", headers=headers
    )
    assert first_eval.status_code == 200
    assert first_eval.json()["status"] == "RUNNING"

    for _ in range(4):
        assert _chat(client, admin["token"], "z-ai/m1:free").status_code == 200
    second_eval = client.post(
        f"/v1/admin/calibration/experiments/{obs_id}/evaluate", headers=headers
    )
    assert second_eval.status_code == 200, second_eval.text
    completed = second_eval.json()
    assert completed["status"] == "COMPLETED"
    assert completed["outcome"] == "observation_completed"
    assert completed["canaryActive"] is False
    assert completed["metrics"]["observation"]["attempts"] == 5
    assert (
        client.post(f"/v1/admin/calibration/experiments/{obs_id}/stop", headers=headers).status_code
        == 409
    )

    # CANARY 实验：规则被临时改写，控制/处理组按稳定桶分流，结束后规则恢复
    canary = client.post(
        "/v1/admin/calibration/experiments",
        headers=headers,
        json={
            "mode": "CANARY",
            "parameter": "scheduling.health.weight",
            "candidateValue": 3.0,
            "canaryPercent": 25,
            "durationMinutes": 60,
            "minSamples": 5,
            "stopWhenMinSamplesReached": True,
        },
    )
    assert canary.status_code == 200, canary.text
    canary_body = canary.json()
    canary_id = canary_body["id"]
    assert canary_body["targetRule"] == "health"
    assert canary_body["baselineValue"] == "2.0000"
    assert canary_body["candidateValue"] == "3.0000"
    assert canary_body["canaryPercent"] == 25
    assert canary_body["canaryActive"] is True
    rule = client.get("/v1/admin/scheduling/rules/health", headers=headers).json()
    assert rule["overridden"] is True
    assert rule["baseWeight"] == 2.0 and rule["canaryWeight"] == 3.0
    assert rule["canaryPercent"] == 25
    assert rule["description"] == f"calibration experiment {canary_id}"

    def bucket_for(key_id: str) -> int:
        context = scheduling.SchedulingContext(
            pool="text",
            api_key_id=key_id,
            token_estimate=0,
            required_priority=0,
            request_weight=1.0,
            required_context_tokens=1,
            request_type="STANDARD",
        )
        return scheduling.canary_bucket(context)

    candidates = [admin, *others]
    treatment = next(item for item in candidates if bucket_for(item["key_id"]) < 25 * 100)
    control = next(item for item in candidates if bucket_for(item["key_id"]) >= 25 * 100)
    assert _chat(client, control["token"], "z-ai/m1:free").status_code == 200
    assert _chat(client, treatment["token"], "z-ai/m1:free").status_code == 200
    services = client.app.state.services
    for _ in range(4):
        services.calibration.record_attempt(canary_id, "CONTROL", True, 100)
        services.calibration.record_attempt(canary_id, "TREATMENT", True, 100)
    canary_eval = client.post(
        f"/v1/admin/calibration/experiments/{canary_id}/evaluate", headers=headers
    )
    assert canary_eval.status_code == 200, canary_eval.text
    canary_result = canary_eval.json()
    assert canary_result["status"] == "COMPLETED"
    assert canary_result["outcome"] == "candidate_eligible_for_review"
    assert canary_result["metrics"]["control"]["attempts"] == 5
    assert canary_result["metrics"]["treatment"]["attempts"] == 5
    restored = client.get("/v1/admin/scheduling/rules/health", headers=headers).json()
    assert restored["overridden"] is False and restored["baseWeight"] == 2.0

    promoted = client.post(
        f"/v1/admin/calibration/experiments/{canary_id}/promote", headers=headers
    )
    assert promoted.status_code == 200, promoted.text
    assert promoted.json()["status"] == "PROMOTED"
    assert promoted.json()["outcome"] == "candidate_promoted"
    promoted_rule = client.get("/v1/admin/scheduling/rules/health", headers=headers).json()
    assert promoted_rule["baseWeight"] == 3.0
    assert promoted_rule["description"] == f"promoted calibration experiment {canary_id}"
    assert client.delete("/v1/admin/scheduling/rules/health", headers=headers).status_code == 200
    assert (
        client.post(
            f"/v1/admin/calibration/experiments/{canary_id}/promote", headers=headers
        ).status_code
        == 409
    )

    # 守卫触发自动回滚
    guard = client.post(
        "/v1/admin/calibration/experiments",
        headers=headers,
        json={
            "mode": "CANARY",
            "parameter": "scheduling.health.weight",
            "candidateValue": 3.0,
            "canaryPercent": 20,
            "durationMinutes": 60,
            "minSamples": 5,
        },
    )
    assert guard.status_code == 200, guard.text
    guard_id = guard.json()["id"]
    for _ in range(5):
        services.calibration.record_attempt(guard_id, "CONTROL", True, 100)
        services.calibration.record_attempt(guard_id, "TREATMENT", False, 120, "rate_limited", 429)
    guard_eval = client.post(
        f"/v1/admin/calibration/experiments/{guard_id}/evaluate", headers=headers
    )
    assert guard_eval.status_code == 200, guard_eval.text
    guard_body = guard_eval.json()
    assert guard_body["status"] == "ROLLED_BACK"
    assert guard_body["outcome"] == "guardrail_breach"
    assert "treatment_failure_rate_guardrail" in guard_body["decisionReason"]
    assert "treatment_rate_limit_guardrail" in guard_body["decisionReason"]
    assert (
        client.get("/v1/admin/scheduling/rules/health", headers=headers).json()["overridden"]
        is False
    )

    # 人工规则漂移检测
    drift = client.post(
        "/v1/admin/calibration/experiments",
        headers=headers,
        json={
            "mode": "CANARY",
            "parameter": "scheduling.health.weight",
            "candidateValue": 3.0,
            "canaryPercent": 10,
            "durationMinutes": 60,
            "minSamples": 5,
        },
    )
    assert drift.status_code == 200, drift.text
    drift_id = drift.json()["id"]
    external = client.put(
        "/v1/admin/scheduling/rules/health",
        headers=headers,
        json={"baseWeight": 1.5, "enabled": True, "description": "external"},
    )
    assert external.status_code == 200
    stopped = client.post(
        f"/v1/admin/calibration/experiments/{drift_id}/stop",
        headers=headers,
        json={"reason": "operator"},
    )
    assert stopped.status_code == 200
    assert stopped.json()["status"] == "FAILED"
    assert stopped.json()["outcome"] == "rule_drift_detected"
    assert client.delete("/v1/admin/scheduling/rules/health", headers=headers).status_code == 200

    # 手动停止与复盘/对比可视化（含 HTML 转义）
    notes_payload = "<script>alert(1)</script>"
    manual = client.post(
        "/v1/admin/calibration/experiments",
        headers=headers,
        json={
            "mode": "OBSERVATION",
            "parameter": "relay.alert.minimum-samples",
            "candidateValue": 8,
            "minSamples": 5,
            "notes": notes_payload,
        },
    )
    assert manual.status_code == 200, manual.text
    manual_id = manual.json()["id"]
    stopped_manual = client.post(
        f"/v1/admin/calibration/experiments/{manual_id}/stop",
        headers=headers,
        json={"reason": "manual_abort"},
    )
    assert stopped_manual.status_code == 200
    assert stopped_manual.json()["status"] == "CANCELLED"
    assert stopped_manual.json()["outcome"] == "manual_cancelled"
    assert stopped_manual.json()["decisionReason"] == "manual_abort"

    visual = client.get(f"/v1/admin/calibration/experiments/{manual_id}/visualize", headers=headers)
    assert visual.status_code == 200
    assert visual.headers["content-type"].startswith("text/html")
    assert "default-src 'none'" in visual.headers["content-security-policy"]
    assert visual.headers["x-content-type-options"] == "nosniff"
    assert "<svg" in visual.text
    assert notes_payload not in visual.text
    assert "&lt;script&gt;alert(1)&lt;/script&gt;" in visual.text

    comparison = client.get(
        "/v1/admin/calibration/experiments/compare",
        headers=headers,
        params={"from": obs_id, "to": manual_id},
    )
    assert comparison.status_code == 200, comparison.text
    assert comparison.json()["comparable"] is True
    assert comparison.json()["fromId"] == obs_id
    assert (
        client.get(
            "/v1/admin/calibration/experiments/compare",
            headers=headers,
            params={"from": obs_id, "to": obs_id},
        ).status_code
        == 400
    )
    compare_visual = client.get(
        "/v1/admin/calibration/experiments/compare/visualize",
        headers=headers,
        params={"from": obs_id, "to": manual_id},
    )
    assert compare_visual.status_code == 200
    assert "<svg" in compare_visual.text
    assert "校准实验历史对比" in compare_visual.text

    listed = client.get("/v1/admin/calibration/experiments?limit=10", headers=headers).json()
    assert len(listed) >= 5
    assert (
        client.get("/v1/admin/calibration/experiments/missing", headers=headers).status_code == 404
    )
    assert (
        client.get("/v1/admin/calibration/experiments", headers=others[0]["headers"]).status_code
        == 403
    )

    # 参数校验
    invalid_mode = client.post(
        "/v1/admin/calibration/experiments",
        headers=headers,
        json={"mode": "BAD", "parameter": "relay.alert.minimum-samples", "candidateValue": 1},
    )
    assert invalid_mode.status_code == 400
    invalid_parameter = client.post(
        "/v1/admin/calibration/experiments",
        headers=headers,
        json={"mode": "OBSERVATION", "parameter": "unknown.param", "candidateValue": 1},
    )
    assert invalid_parameter.status_code == 400
    invalid_canary_param = client.post(
        "/v1/admin/calibration/experiments",
        headers=headers,
        json={"mode": "CANARY", "parameter": "relay.context.recent-messages", "candidateValue": 2},
    )
    assert invalid_canary_param.status_code == 400


def test_calibration_plans_run_and_scheduler(client_factory) -> None:
    provider = FakeProvider(
        models=[refresh_model("z-ai/m1:free")],
        chat_queue=[upstream_response("ok") for _ in range(5)],
    )
    client, _, _ = client_factory(provider)
    admin = _register(client, "admin")
    headers = admin["headers"]
    assert client.post("/v1/models/refresh", headers=headers).status_code == 200
    future = _future_local(2)
    plan_body = {
        "mode": "OBSERVATION",
        "parameter": "relay.alert.minimum-samples",
        "candidateValue": 9,
        "durationMinutes": 30,
        "minSamples": 5,
        "notes": "schedule plan",
        "scheduledAt": future,
    }
    created = client.post("/v1/admin/calibration/plans", headers=headers, json=plan_body)
    assert created.status_code == 200, created.text
    plan = created.json()
    plan_id = plan["id"]
    assert plan["status"] == "PENDING" and plan["enabled"] is True
    assert plan["experimentId"] is None and plan["experiment"] is None
    assert plan["scheduledAt"]

    updated_body = {**plan_body, "candidateValue": 11, "notes": "updated"}
    updated = client.put(
        f"/v1/admin/calibration/plans/{plan_id}", headers=headers, json=updated_body
    )
    assert updated.status_code == 200, updated.text
    assert updated.json()["candidateValue"] == "11.0000"
    assert updated.json()["notes"] == "updated"

    past = client.post(
        "/v1/admin/calibration/plans",
        headers=headers,
        json={**plan_body, "scheduledAt": _future_local(-1)},
    )
    assert past.status_code == 400
    too_far = client.post(
        "/v1/admin/calibration/plans",
        headers=headers,
        json={**plan_body, "scheduledAt": _future_local(24 * 40)},
    )
    assert too_far.status_code == 400

    ran = client.post(f"/v1/admin/calibration/plans/{plan_id}/run", headers=headers)
    assert ran.status_code == 200, ran.text
    ran_body = ran.json()
    assert ran_body["status"] == "RUNNING"
    assert ran_body["experimentId"]
    assert ran_body["experiment"]["id"] == ran_body["experimentId"]
    assert ran_body["experiment"]["planId"] == plan_id
    experiment_id = ran_body["experimentId"]

    # 已有运行中实验时，新计划手动运行 409 且保持 PENDING
    second = client.post("/v1/admin/calibration/plans", headers=headers, json=plan_body).json()
    conflict = client.post(f"/v1/admin/calibration/plans/{second['id']}/run", headers=headers)
    assert conflict.status_code == 409
    assert (
        client.get(f"/v1/admin/calibration/plans/{second['id']}", headers=headers).json()["status"]
        == "PENDING"
    )

    stopped = client.post(
        f"/v1/admin/calibration/experiments/{experiment_id}/stop", headers=headers
    )
    assert stopped.status_code == 200
    reconciled = client.get(f"/v1/admin/calibration/plans/{plan_id}", headers=headers)
    assert reconciled.json()["status"] == "CANCELLED"
    assert reconciled.json()["endedAt"]
    assert (
        client.delete(f"/v1/admin/calibration/plans/{plan_id}", headers=headers).status_code == 200
    )
    assert client.get(f"/v1/admin/calibration/plans/{plan_id}", headers=headers).status_code == 404

    cancelled = client.post(f"/v1/admin/calibration/plans/{second['id']}/cancel", headers=headers)
    assert cancelled.status_code == 200
    assert cancelled.json()["status"] == "CANCELLED"
    assert cancelled.json()["enabled"] is False
    assert (
        client.put(
            f"/v1/admin/calibration/plans/{second['id']}", headers=headers, json=plan_body
        ).status_code
        == 409
    )

    # 到期计划由调度器启动
    due_plan = client.post("/v1/admin/calibration/plans", headers=headers, json=plan_body).json()
    if due_plan["status"] != "PENDING":
        assert due_plan["status"] == "PENDING", due_plan
    services = client.app.state.services
    past_ms = int(
        (datetime.now(ZoneInfo("Asia/Shanghai")) - timedelta(minutes=5)).timestamp() * 1000
    )
    with services.database.engine.begin() as conn:
        conn.execute(
            update(CALIBRATION_EXPERIMENT_PLANS)
            .where(CALIBRATION_EXPERIMENT_PLANS.c.id == due_plan["id"])
            .values(scheduled_at=past_ms)
        )
    result = services.calibration.run_scheduled()
    assert result["skipped"] is False
    started_results = [item for item in result["planResults"] if item["planId"] == due_plan["id"]]
    assert started_results and started_results[0]["action"] == "STARTED"
    after = client.get(f"/v1/admin/calibration/plans/{due_plan['id']}", headers=headers).json()
    assert after["status"] == "RUNNING"
    assert after["experimentId"]
    due_experiment = after["experimentId"]
    assert (
        client.post(
            f"/v1/admin/calibration/experiments/{due_experiment}/stop", headers=headers
        ).status_code
        == 200
    )
    assert (
        client.get(f"/v1/admin/calibration/plans/{due_plan['id']}", headers=headers).json()[
            "status"
        ]
        == "CANCELLED"
    )

    # 计划列表与鉴权
    listed = client.get("/v1/admin/calibration/plans?limit=10", headers=headers)
    assert listed.status_code == 200 and isinstance(listed.json(), list)
    assert client.get("/v1/admin/calibration/plans").status_code == 401
    assert (
        client.get(
            f"/v1/admin/calibration/plans/{due_plan['id']}", headers=auth_headers("bad")
        ).status_code
        == 401
    )

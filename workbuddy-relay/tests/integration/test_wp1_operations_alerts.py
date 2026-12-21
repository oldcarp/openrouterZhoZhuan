from __future__ import annotations

import json
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from app.alerts import AlertEvaluator
from app.metrics import RelayMetrics
from app.provider.openrouter import UpstreamError
from tests.conftest import (
    FakeProvider,
    auth_headers,
    make_settings,
    register_user,
    upstream_response,
)


def test_alerts_endpoint_shape_and_permissions(client_factory) -> None:
    client, _, _ = client_factory()
    admin = register_user(client, "admin")
    normal = register_user(client, "normal-user")

    assert client.get("/v1/admin/alerts").status_code == 401
    assert client.get("/v1/admin/alerts", headers=auth_headers(normal)).status_code == 403

    response = client.get("/v1/admin/alerts", headers=auth_headers(admin))
    assert response.status_code == 200
    payload = response.json()
    assert set(payload) == {"last_evaluated_at", "alerts"}
    assert payload["last_evaluated_at"] > 0
    names = [item["alert"] for item in payload["alerts"]]
    assert names == [
        "queue_rejection_rate",
        "entry_rate_limit_rate",
        "upstream_429_rate",
        "model_switch_rate",
        "upstream_error_rate",
    ]
    for item in payload["alerts"]:
        assert set(item) == {
            "alert",
            "active",
            "rate",
            "threshold",
            "numerator",
            "denominator",
            "samples",
            "evaluatedAtEpochMilli",
        }
        assert item["active"] is False
        assert item["threshold"] >= 0.0

    metrics_text = client.get("/actuator/prometheus").text
    assert 'relay_alert_active{alert="queue_rejection_rate"} 0.0' in metrics_text
    for name in names:
        assert f'relay_alert_active{{alert="{name}"}}' in metrics_text
        assert f'relay_alert_rate{{alert="{name}"}}' in metrics_text


def test_alert_evaluator_sliding_window_thresholds_and_gauges(tmp_path) -> None:
    clock = [1000.0]
    settings = make_settings(
        tmp_path,
        relay_alert_window_seconds=300,
        relay_alert_minimum_samples=5,
        relay_alert_entry_rate_limit_rate=0.10,
        relay_alert_upstream_error_rate=0.05,
    )
    metrics = RelayMetrics()
    evaluator = AlertEvaluator(metrics, settings, clock=lambda: clock[0])

    # 不足最小样本数：4 次失败（100%）不触发
    for _ in range(4):
        metrics.upstream_attempts.labels(model="m", result="false").inc()
    evaluator.evaluate_now()
    state = {item["alert"]: item for item in evaluator.statuses()}
    assert state["upstream_error_rate"]["active"] is False
    assert state["upstream_error_rate"]["denominator"] == 4.0
    assert state["upstream_error_rate"]["rate"] == 0.0

    # 入口限流率 50/100 = 0.5 >= 0.10 触发
    for _ in range(100):
        metrics.entry_requests.inc()
    for _ in range(50):
        metrics.rate_limited.inc()
    clock[0] = 1060.0
    evaluator.evaluate_now()
    state = {item["alert"]: item for item in evaluator.statuses()}
    entry = state["entry_rate_limit_rate"]
    assert entry["active"] is True
    assert abs(entry["rate"] - 0.5) < 1e-9
    assert entry["numerator"] == 50.0
    assert entry["denominator"] == 100.0
    assert entry["evaluatedAtEpochMilli"] == 1_060_000
    assert evaluator.last_evaluated_at_epoch_milli() == 1_060_000
    assert (
        metrics.registry.get_sample_value(
            "relay_alert_active", {"alert": "entry_rate_limit_rate"}
        )
        == 1.0
    )
    assert abs(
        metrics.registry.get_sample_value(
            "relay_alert_rate", {"alert": "entry_rate_limit_rate"}
        )
        - 0.5
    ) < 1e-9
    # 仍未达到 5 个样本的上游错误率保持未触发
    assert state["upstream_error_rate"]["active"] is False

    # 滑出 300 秒窗口后回到 0 并恢复
    clock[0] = 1400.0
    evaluator.evaluate_now()
    state = {item["alert"]: item for item in evaluator.statuses()}
    assert state["entry_rate_limit_rate"]["active"] is False
    assert state["entry_rate_limit_rate"]["rate"] == 0.0
    assert (
        metrics.registry.get_sample_value(
            "relay_alert_active", {"alert": "entry_rate_limit_rate"}
        )
        == 0.0
    )

    # 关闭开关后不再改变状态
    metrics.rate_limited.inc(500)
    settings.relay_alert_enabled = False
    evaluator.evaluate_now()
    assert evaluator.last_evaluated_at_epoch_milli() == 1_400_000


def test_operational_events_validation_and_summary(client_factory) -> None:
    client, settings, _ = client_factory()
    admin = register_user(client, "admin")
    normal = register_user(client, "normal-user")
    headers = auth_headers(admin)

    assert (
        client.post("/v1/admin/operations/events", json={"eventType": "x", "status": "success"})
        .status_code
        == 401
    )
    assert (
        client.post(
            "/v1/admin/operations/events",
            headers=auth_headers(normal),
            json={"eventType": "x", "status": "success"},
        ).status_code
        == 403
    )

    created = client.post(
        "/v1/admin/operations/events",
        headers=headers,
        json={
            "eventType": "Model.Refresh",
            "status": "success",
            "source": "  ops-worker  ",
            "details": {"count": 6, "note": "中文"},
        },
    )
    assert created.status_code == 200, created.text
    body = created.json()
    assert body["id"] > 0
    assert body["eventType"] == "model.refresh"
    assert body["status"] == "success"
    assert body["source"] == "ops-worker"
    assert json.loads(body["detailsJson"]) == {"count": 6, "note": "中文"}
    assert body["occurredAt"] and body["recordedAt"]

    invalid_payloads = [
        {"status": "success"},
        {"eventType": "bad type!", "status": "success"},
        {"eventType": "ok.event", "status": "unknown"},
        {"eventType": "ok.event", "status": "success", "details": {"blob": "x" * 20_000}},
        {"eventType": "ok.event", "status": "success", "details": ["not", "object"]},
        {"eventType": "ok.event", "status": "success", "occurredAt": "not-a-date"},
        {
            "eventType": "ok.event",
            "status": "success",
            "occurredAt": (datetime.now(ZoneInfo(settings.business_timezone)) + timedelta(days=1))
            .replace(tzinfo=None)
            .isoformat(timespec="seconds"),
        },
    ]
    for payload in invalid_payloads:
        bad = client.post("/v1/admin/operations/events", headers=headers, json=payload)
        assert bad.status_code == 400, (payload, bad.status_code, bad.text)

    now = datetime.now(ZoneInfo(settings.business_timezone))
    for event_type, status, days_ago in (
        ("model.refresh", "failed", 0),
        ("model.refresh", "degraded", 1),
        ("key.rotate", "warning", 2),
        ("key.rotate", "success", 2),
        ("old.event", "failed", 20),
    ):
        occurred = (now - timedelta(days=days_ago)).isoformat(timespec="seconds")
        response = client.post(
            "/v1/admin/operations/events",
            headers=headers,
            json={
                "eventType": event_type,
                "status": status,
                "occurredAt": occurred,
                "source": "test",
            },
        )
        assert response.status_code == 200, response.text

    summary = client.get("/v1/admin/operations/events/summary?days=7", headers=headers)
    assert summary.status_code == 200
    data = summary.json()
    assert data["windowDays"] == 7
    assert data["total"] == 5  # 近 7 天 5 条；old.event（20 天前）被排除
    assert data["byType"]["model.refresh"] == 3
    assert data["byType"]["key.rotate"] == 2
    assert "old.event" not in data["byType"]
    assert data["successes"] == 2
    assert data["degraded"] == 2
    assert data["failed"] == 1
    assert data["byStatus"] == {"success": 2, "failed": 1, "degraded": 1, "warning": 1}
    assert data["oldestOccurredAt"] and data["newestOccurredAt"]
    type_summaries = {item["eventType"]: item for item in data["typeSummaries"]}
    assert type_summaries["model.refresh"]["total"] == 3
    assert type_summaries["model.refresh"]["failed"] == 1
    assert abs(type_summaries["model.refresh"]["failureRate"] - 1 / 3) < 1e-9
    assert abs(type_summaries["key.rotate"]["failureRate"]) < 1e-9

    wider = client.get("/v1/admin/operations/events/summary?days=30", headers=headers).json()
    assert wider["total"] == 6 and "old.event" in wider["byType"]
    default = client.get("/v1/admin/operations/events/summary", headers=headers).json()
    assert default["windowDays"] == 7
    clamped = client.get("/v1/admin/operations/events/summary?days=500", headers=headers).json()
    assert clamped["windowDays"] == 90
    forbidden = client.get("/v1/admin/operations/events/summary", headers=auth_headers(normal))
    assert forbidden.status_code == 403


def test_operational_metrics_flush_rates_and_chat_accounting(client_factory) -> None:
    provider = FakeProvider(
        chat_queue=[
            upstream_response(content="pong"),
            UpstreamError(429, "rate_limited", "上游限流", retry_after_ms=0),
            upstream_response(content="after-429"),
            UpstreamError(500, "upstream_error", "上游异常"),
            UpstreamError(502, "upstream_error", "上游异常"),
        ]
    )
    client, _, _ = client_factory(provider)
    admin = register_user(client, "admin")
    headers = auth_headers(admin)
    services = client.app.state.services

    # 1) 成功请求
    ok = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hi"}]},
    )
    assert ok.status_code == 200
    # 2) 429 重试一次后成功（retry_after=0，不计 backoff；计 1 次 cooldown）
    retried = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hi again"}]},
    )
    assert retried.status_code == 200
    # 3) 两个候选都 500/502 => 503，chat_failures +1，upstream attempts +2 / failures +2
    failed = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "boom"}]},
    )
    assert failed.status_code == 503

    summary = client.get("/v1/admin/operations/metrics?days=1", headers=headers)
    assert summary.status_code == 200, summary.text
    data = summary.json()
    assert data["windowDays"] == 1
    assert data["entryRequests"] == 3
    assert data["chatRequests"] == 3
    assert data["chatFailures"] == 1
    assert data["upstreamAttempts"] == 5
    assert data["upstreamFailures"] == 3
    assert data["cooldowns"] == 1
    assert data["backoffs"] == 0
    assert data["switches"] == 0
    assert abs(data["chatFailureRate"] - 1 / 3) < 1e-9
    assert abs(data["upstreamErrorRate"] - 3 / 5) < 1e-9
    assert abs(data["upstream429Rate"] - 1 / 5) < 1e-9
    assert data["entryRateLimitRate"] == 0.0

    assert services.operations.flush() is True  # 空缓冲幂等
    services.operations.increment("rate_limited", 2)
    services.operations.increment("queue_rejected", 1)
    second = client.get("/v1/admin/operations/metrics?days=1", headers=headers).json()
    assert second["rateLimited"] == 2
    assert second["queueRejected"] == 1
    assert abs(second["entryRateLimitRate"] - 2 / 3) < 1e-9
    assert abs(second["queueRejectionRate"] - 1 / 6) < 1e-9

    prometheus = client.get("/actuator/prometheus").text
    assert "relay_model_rate_limit_cooldown_total 1.0" in prometheus
    unauthorized = client.get("/v1/admin/operations/metrics", headers=auth_headers("invalid"))
    assert unauthorized.status_code == 401

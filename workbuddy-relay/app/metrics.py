from __future__ import annotations

from prometheus_client import (
    CONTENT_TYPE_LATEST,
    CollectorRegistry,
    Counter,
    Gauge,
    generate_latest,
)

ALERT_NAMES = (
    "queue_rejection_rate",
    "entry_rate_limit_rate",
    "upstream_429_rate",
    "model_switch_rate",
    "upstream_error_rate",
)


class RelayMetrics:
    def __init__(self) -> None:
        self.registry = CollectorRegistry()
        self.entry_requests = Counter(
            "relay_entry_requests_total",
            "Requests entering the relay API",
            registry=self.registry,
        )
        self.chat_requests = Counter(
            "relay_chat_requests_total",
            "Chat requests by result",
            ["result"],
            registry=self.registry,
        )
        self.rate_limited = Counter(
            "relay_rate_limited_total",
            "Entry rate limited requests",
            registry=self.registry,
        )
        self.upstream_attempts = Counter(
            "relay_upstream_attempts_total",
            "Upstream OpenRouter attempts",
            ["model", "result"],
            registry=self.registry,
        )
        self.model_switches = Counter(
            "relay_model_switches_total",
            "Automatic model switches",
            ["from_model", "to_model"],
            registry=self.registry,
        )
        self.upstream_queue_active = Gauge(
            "relay_upstream_queue_active",
            "Active upstream requests in this process",
            registry=self.registry,
        )
        self.upstream_queue_rejected = Counter(
            "relay_upstream_queue_rejected_total",
            "Upstream requests rejected because shared concurrency slots were exhausted",
            registry=self.registry,
        )
        self.model_health_probes = Counter(
            "relay_model_health_probes_total",
            "Model health probe results",
            ["model", "result"],
            registry=self.registry,
        )
        self.model_rate_limit_cooldown = Counter(
            "relay_model_rate_limit_cooldown_total",
            "Upstream 429 rate-limit cooldowns applied to models",
            registry=self.registry,
        )
        self.alert_active = Gauge(
            "relay_alert_active",
            "In-app threshold alert state (1=active, 0=ok)",
            ["alert"],
            registry=self.registry,
        )
        self.alert_rate = Gauge(
            "relay_alert_rate",
            "In-app threshold alert observed rate",
            ["alert"],
            registry=self.registry,
        )
        for _name in ALERT_NAMES:
            self.alert_active.labels(alert=_name).set(0)
            self.alert_rate.labels(alert=_name).set(0)

    def render(self) -> bytes:
        return generate_latest(self.registry)

    @staticmethod
    def content_type() -> str:
        return CONTENT_TYPE_LATEST

from __future__ import annotations

from prometheus_client import (
    CONTENT_TYPE_LATEST,
    CollectorRegistry,
    Counter,
    Gauge,
    generate_latest,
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

    def render(self) -> bytes:
        return generate_latest(self.registry)

    @staticmethod
    def content_type() -> str:
        return CONTENT_TYPE_LATEST

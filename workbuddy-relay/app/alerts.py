from __future__ import annotations

import logging
import time
from collections import deque
from collections.abc import Callable
from typing import Any

from .config import Settings
from .metrics import ALERT_NAMES, RelayMetrics

logger = logging.getLogger(__name__)

MAX_SAMPLES = 1_000
_COUNTER_KEYS = (
    "queue_rejected",
    "entry_requests",
    "rate_limited",
    "upstream_attempts",
    "upstream_failures",
    "cooldown",
    "switches",
    "chat_requests",
)
_THRESHOLD_ATTRS = {
    "queue_rejection_rate": "relay_alert_queue_rejection_rate",
    "entry_rate_limit_rate": "relay_alert_entry_rate_limit_rate",
    "upstream_429_rate": "relay_alert_upstream_429_rate",
    "model_switch_rate": "relay_alert_switch_rate",
    "upstream_error_rate": "relay_alert_upstream_error_rate",
}


def _parse_totals(text: str) -> dict[str, float]:
    """从 Prometheus 文本中汇总应用内告警用到的累计计数器。"""
    totals = {key: 0.0 for key in _COUNTER_KEYS}
    single = {
        "relay_upstream_queue_rejected_total": "queue_rejected",
        "relay_entry_requests_total": "entry_requests",
        "relay_rate_limited_total": "rate_limited",
        "relay_model_rate_limit_cooldown_total": "cooldown",
    }
    for line in text.splitlines():
        if not line or line.startswith("#"):
            continue
        head, _, raw_value = line.rpartition(" ")
        try:
            value = float(raw_value)
        except ValueError:
            continue
        if head == "relay_upstream_attempts_total" or head.startswith(
            "relay_upstream_attempts_total{"
        ):
            totals["upstream_attempts"] += value
            if 'result="false"' in head:
                totals["upstream_failures"] += value
        elif head == "relay_model_switches_total" or head.startswith("relay_model_switches_total{"):
            totals["switches"] += value
        elif head == "relay_chat_requests_total" or head.startswith("relay_chat_requests_total{"):
            totals["chat_requests"] += value
        elif head in single:
            totals[single[head]] += value
    return totals


class AlertEvaluator:
    """基于本实例计数器的滑动窗口阈值告警（对应旧 AlertEvaluator）。

    多实例生产以 Prometheus/Alertmanager 聚合告警为主；本评估器用于单实例自检
    与管理接口 /v1/admin/alerts 展示，同时暴露 relay_alert_active / relay_alert_rate。
    """

    def __init__(
        self,
        metrics: RelayMetrics,
        settings: Settings,
        clock: Callable[[], float] = time.time,
    ) -> None:
        self.metrics = metrics
        self.settings = settings
        self._clock = clock
        self._states: dict[str, dict[str, Any]] = {}
        for name in ALERT_NAMES:
            self._states[name] = {
                "alert": name,
                "active": False,
                "rate": 0.0,
                "threshold": float(getattr(settings, _THRESHOLD_ATTRS[name])),
                "numerator": 0.0,
                "denominator": 0.0,
                "samples": 0,
                "evaluatedAtEpochMilli": 0,
            }
        self._last_evaluated_ms = self._now_ms()
        self._last_snapshot = self._snapshot()
        self._history: deque[tuple[int, dict[str, float]]] = deque(
            [(self._last_evaluated_ms, self._last_snapshot)]
        )

    def _now_ms(self) -> int:
        return int(self._clock() * 1000)

    def _snapshot(self) -> dict[str, float]:
        return _parse_totals(self.metrics.render().decode("utf-8", "replace"))

    def _window_baseline(self, now_ms: int) -> dict[str, float]:
        cutoff = now_ms - max(1, self.settings.relay_alert_window_seconds) * 1000
        while self._history and self._history[0][0] < cutoff:
            self._history.popleft()
        return self._history[0][1] if self._history else self._last_snapshot

    def evaluate_now(self) -> None:
        if not self.settings.relay_alert_enabled:
            return
        now = self._now_ms()
        current = self._snapshot()
        baseline = self._window_baseline(now)
        delta = {
            key: max(0.0, current.get(key, 0.0) - baseline.get(key, 0.0)) for key in _COUNTER_KEYS
        }
        minimum = max(1, self.settings.relay_alert_minimum_samples)
        ratios = {
            "queue_rejection_rate": (
                delta["queue_rejected"],
                delta["upstream_attempts"] + delta["queue_rejected"],
            ),
            "entry_rate_limit_rate": (delta["rate_limited"], delta["entry_requests"]),
            "upstream_429_rate": (delta["cooldown"], delta["upstream_attempts"]),
            "model_switch_rate": (delta["switches"], delta["chat_requests"]),
            "upstream_error_rate": (delta["upstream_failures"], delta["upstream_attempts"]),
        }
        for name in ALERT_NAMES:
            numerator, denominator = ratios[name]
            threshold = float(getattr(self.settings, _THRESHOLD_ATTRS[name]))
            self._update(name, numerator, denominator, threshold, minimum, now)
        self._history.append((now, current))
        while len(self._history) > MAX_SAMPLES:
            self._history.popleft()
        self._last_snapshot = current
        self._last_evaluated_ms = now

    def _update(
        self,
        name: str,
        numerator: float,
        denominator: float,
        threshold: float,
        minimum_samples: int,
        now_ms: int,
    ) -> None:
        rate = (
            numerator / denominator
            if denominator >= minimum_samples and denominator > 0.0
            else 0.0
        )
        active = denominator >= minimum_samples and rate >= threshold
        state = self._states[name]
        was_active = bool(state["active"])
        state.update(
            {
                "active": active,
                "rate": rate,
                "threshold": threshold,
                "numerator": numerator,
                "denominator": denominator,
                "samples": int(max(0.0, denominator)),
                "evaluatedAtEpochMilli": now_ms,
            }
        )
        self.metrics.alert_active.labels(alert=name).set(1 if active else 0)
        self.metrics.alert_rate.labels(alert=name).set(rate)
        if active and not was_active:
            logger.warning(
                "监控告警触发: alert=%s, rate=%.4f, threshold=%s, numerator=%s, denominator=%s",
                name,
                rate,
                threshold,
                numerator,
                denominator,
            )
        elif not active and was_active:
            logger.info("监控告警恢复: alert=%s, rate=%.4f, threshold=%s", name, rate, threshold)

    def statuses(self) -> list[dict[str, Any]]:
        return [dict(self._states[name]) for name in ALERT_NAMES]

    def last_evaluated_at_epoch_milli(self) -> int:
        return self._last_evaluated_ms

    def snapshot_payload(self) -> dict[str, Any]:
        return {
            "last_evaluated_at": self._last_evaluated_ms,
            "alerts": self.statuses(),
        }

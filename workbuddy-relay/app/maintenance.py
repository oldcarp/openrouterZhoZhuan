from __future__ import annotations

import asyncio
import logging
from typing import Any

from .config import Settings
from .coordination import LeaseLockManager
from .metrics import RelayMetrics
from .models.service import ModelService
from .sessions import SessionService

logger = logging.getLogger(__name__)
DAILY_MODEL_CHECK_JOB = "job:model-daily-check"
SESSION_RETENTION_JOB = "job:session-retention"


class MaintenanceService:
    def __init__(
        self,
        settings: Settings,
        models: ModelService,
        sessions: SessionService,
        locks: LeaseLockManager,
        metrics: RelayMetrics,
    ) -> None:
        self.settings = settings
        self.models = models
        self.sessions = sessions
        self.locks = locks
        self.metrics = metrics

    async def daily_model_check(self, provider: Any, retry: bool = False) -> dict[str, Any]:
        """每日免费模型判定：刷新目录 → 每个模型间隔询问 N 次 → 按多数结果决定当日可用性。

        retry=True 为模型池全空时的恢复探测：每个模型只问 1 次，避免频繁消耗免费额度。
        本轮全部探测失败时保留上一轮可用状态并标记 retryNeeded，防止瞬时故障把模型池清空。
        """
        lease = self.locks.try_acquire(
            DAILY_MODEL_CHECK_JOB, self.settings.relay_coordination_lease_ms
        )
        if lease is None:
            return {
                "status": "skipped",
                "reason": "lease_busy",
                "retry": retry,
                "models": 0,
                "available": 0,
                "retainedAvailable": 0,
                "unavailable": 0,
                "probes": 0,
                "retryNeeded": False,
                "results": [],
            }
        await lease.start_heartbeat(self.settings.relay_coordination_lease_ms)
        try:
            await self.models.refresh(provider)
            if retry:
                attempts = 1
            else:
                attempts = max(1, int(self.settings.relay_daily_model_check_attempts))
            interval = max(0, int(self.settings.relay_daily_model_check_interval_seconds))
            required = attempts // 2 + 1
            models = self.models.list_enabled(include_unavailable=True)
            previous = {
                model["id"]: (
                    bool(model["china_available"]),
                    float(model["health_score"] or 0.0),
                )
                for model in models
            }
            probes = 0
            outcomes: list[tuple[str, bool]] = []
            results: list[dict[str, Any]] = []
            for model in models:
                successes = 0
                for _ in range(attempts):
                    if probes > 0 and interval > 0:
                        await asyncio.sleep(interval)
                    probes += 1
                    try:
                        is_healthy = bool(await provider.probe(model["id"]))
                    except Exception:
                        logger.exception("daily model probe failed model=%s", model["id"])
                        is_healthy = False
                    successes += int(is_healthy)
                    self.metrics.model_health_probes.labels(
                        model=model["id"],
                        result="true" if is_healthy else "false",
                    ).inc()
                is_available = successes >= required
                outcomes.append((model["id"], is_available))
                results.append(
                    {
                        "modelId": model["id"],
                        "attempts": attempts,
                        "successes": successes,
                        "available": is_available,
                    }
                )
            available = sum(1 for _, is_available in outcomes if is_available)
            retry_needed = bool(models) and available == 0
            if retry_needed:
                # 上游/网络瞬时故障导致本轮全失败：保留上一轮名单，稍后单次探测恢复
                for model in models:
                    prev_available, prev_health = previous[model["id"]]
                    self.models.update_health(
                        model["id"],
                        prev_health,
                        mark_probed=True,
                        available=prev_available,
                    )
                retained = sum(1 for prev_available, _ in previous.values() if prev_available)
                logger.warning(
                    "daily model check all probes failed retry=%s models=%s retainedAvailable=%s",
                    retry,
                    len(models),
                    retained,
                )
            else:
                for model_id, is_available in outcomes:
                    self.models.update_health(
                        model_id,
                        100.0 if is_available else 0.0,
                        mark_probed=True,
                        available=is_available,
                    )
                retained = available
                logger.info(
                    "daily model check finished retry=%s models=%s available=%s probes=%s",
                    retry,
                    len(models),
                    available,
                    probes,
                )
            return {
                "status": "ok",
                "retry": retry,
                "models": len(models),
                "available": available,
                "retainedAvailable": retained,
                "unavailable": len(models) - available,
                "probes": probes,
                "requiredSuccesses": required,
                "retryNeeded": retry_needed,
                "results": results,
            }
        finally:
            await lease.aclose()

    def maintain_sessions(self) -> dict[str, Any]:
        lease = self.locks.try_acquire(
            SESSION_RETENTION_JOB,
            self.settings.relay_coordination_lease_ms,
        )
        if lease is None:
            return {"status": "skipped", "reason": "lease_busy"}
        try:
            result = self.sessions.maintain()
            purged = self.locks.purge_expired()
            return {"status": "ok", **result, "purgedExpiredLocks": purged}
        finally:
            self.locks.release(lease.lock_key, lease.owner_id)

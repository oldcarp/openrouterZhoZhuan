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

    async def daily_model_check(self, provider: Any) -> dict[str, Any]:
        """每日免费模型判定：刷新目录 → 每个模型间隔询问 N 次 → 按多数结果决定当日可用性。"""
        lease = self.locks.try_acquire(
            DAILY_MODEL_CHECK_JOB, self.settings.relay_coordination_lease_ms
        )
        if lease is None:
            return {
                "status": "skipped",
                "reason": "lease_busy",
                "models": 0,
                "available": 0,
                "unavailable": 0,
                "probes": 0,
                "results": [],
            }
        await lease.start_heartbeat(self.settings.relay_coordination_lease_ms)
        try:
            await self.models.refresh(provider)
            attempts = max(1, int(self.settings.relay_daily_model_check_attempts))
            interval = max(0, int(self.settings.relay_daily_model_check_interval_seconds))
            required = attempts // 2 + 1
            models = self.models.list_enabled(include_unavailable=True)
            probes = 0
            available = 0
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
                self.models.update_health(
                    model["id"],
                    100.0 if is_available else 0.0,
                    mark_probed=True,
                    available=is_available,
                )
                if is_available:
                    available += 1
                results.append(
                    {
                        "modelId": model["id"],
                        "attempts": attempts,
                        "successes": successes,
                        "available": is_available,
                    }
                )
            summary = {
                "status": "ok",
                "models": len(models),
                "available": available,
                "unavailable": len(models) - available,
                "probes": probes,
                "requiredSuccesses": required,
                "results": results,
            }
            logger.info(
                "daily model check finished models=%s available=%s probes=%s",
                len(models),
                available,
                probes,
            )
            return summary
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

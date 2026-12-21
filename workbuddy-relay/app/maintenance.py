from __future__ import annotations

import logging
from typing import Any

from .config import Settings
from .coordination import LeaseLockManager
from .db import utc_now_ms
from .metrics import RelayMetrics
from .models.service import ModelService
from .sessions import SessionService

logger = logging.getLogger(__name__)
REFRESH_JOB = "job:model-refresh"
HEALTH_PROBE_JOB = "job:model-health-probe"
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

    async def refresh_models(self, provider: Any) -> list[dict[str, Any]] | None:
        lease = self.locks.try_acquire(REFRESH_JOB, self.settings.relay_coordination_lease_ms)
        if lease is None:
            return None
        await lease.start_heartbeat(self.settings.relay_coordination_lease_ms)
        try:
            return await self.models.refresh(provider)
        finally:
            await lease.aclose()

    async def probe_models(self, provider: Any) -> dict[str, Any]:
        lease = self.locks.try_acquire(HEALTH_PROBE_JOB, self.settings.relay_coordination_lease_ms)
        if lease is None:
            return {
                "status": "skipped",
                "reason": "lease_busy",
                "probed": 0,
                "healthy": 0,
                "unhealthy": 0,
                "cooldownSkipped": 0,
                "results": [],
            }
        await lease.start_heartbeat(self.settings.relay_coordination_lease_ms)
        try:
            now = utc_now_ms()
            cooldown_ms = self.settings.relay_health_probe_cooldown_seconds * 1000
            healthy = 0
            unhealthy = 0
            cooldown_skipped = 0
            results: list[dict[str, Any]] = []
            for model in self.models.list_enabled(include_unavailable=True):
                last_probed = model.get("last_probed_at")
                if (
                    cooldown_ms > 0
                    and model.get("china_available")
                    and float(model.get("health_score") or 0.0) > 0.0
                    and last_probed is not None
                    and now - int(last_probed) < cooldown_ms
                ):
                    cooldown_skipped += 1
                    continue
                try:
                    is_healthy = bool(await provider.probe(model["id"]))
                except Exception:
                    logger.exception("model health probe failed model=%s", model["id"])
                    is_healthy = False
                self.models.update_health(
                    model["id"],
                    100.0 if is_healthy else 0.0,
                    mark_probed=True,
                    available=is_healthy,
                )
                self.metrics.model_health_probes.labels(
                    model=model["id"],
                    result="true" if is_healthy else "false",
                ).inc()
                if is_healthy:
                    healthy += 1
                else:
                    unhealthy += 1
                results.append({"modelId": model["id"], "healthy": is_healthy})
            return {
                "status": "ok",
                "probed": healthy + unhealthy,
                "healthy": healthy,
                "unhealthy": unhealthy,
                "cooldownSkipped": cooldown_skipped,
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

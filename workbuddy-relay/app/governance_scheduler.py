from __future__ import annotations

import logging
from typing import Any

from .config import Settings

logger = logging.getLogger(__name__)

CLEANUP_JOB = "data-governance-cleanup"
SNAPSHOT_JOB = "governance-report-snapshot"
VERIFICATION_JOB = "governance-archive-verification"


class GovernanceScheduler:
    """WP-4 定时任务：治理清理、每日快照与归档对象校验（租约互斥 + 运维事件）。"""

    def __init__(
        self,
        settings: Settings,
        governance: Any,
        snapshots: Any,
        locks: Any,
        audit: Any,
        operations: Any,
    ) -> None:
        self.settings = settings
        self.governance = governance
        self.snapshots = snapshots
        self.locks = locks
        self.audit = audit
        self.operations = operations

    def _try_lock(self, job: str, ttl_ms: int = 300_000) -> Any | None:
        if self.locks is None:
            return True
        return self.locks.try_acquire(job, ttl_ms)

    def _release_lock(self, lease: Any) -> None:
        if self.locks is not None and lease is not True and lease is not None:
            try:
                self.locks.release(lease.lock_key, lease.owner_id)
            except Exception:
                logger.warning("release governance scheduler lease failed job=%s", lease.lock_key)

    def _record_event(
        self, status: str, event_type: str, source: str, job: str, detail: str | None = None
    ) -> None:
        if self.operations is None:
            return
        payload: dict[str, Any] = {"job": job}
        if detail:
            payload["detail"] = str(detail)[:512]
        try:
            self.operations.record_event(
                {
                    "eventType": event_type,
                    "status": status,
                    "source": source,
                    "details": payload,
                }
            )
        except Exception:
            logger.warning("record governance scheduler event failed type=%s", event_type)

    def _audit(
        self, action: str, target_type: str, target_id: str, details: dict[str, Any]
    ) -> None:
        if self.audit is None:
            return
        try:
            self.audit.record(None, action, target_type, target_id, details)
        except Exception:
            logger.warning("record governance scheduler audit failed action=%s", action)

    def run_scheduled_cleanup(self) -> dict[str, Any] | None:
        if not self.settings.relay_governance_enabled:
            return None
        lease = self._try_lock(CLEANUP_JOB, 60_000)
        if lease is None:
            logger.debug("其他实例正在执行数据治理清理，本实例跳过")
            return None
        try:
            result = self.governance._execute_cleanup(False)
            deleted = sum(int(item.get("deletedRows") or 0) for item in result.get("datasets", []))
            logger.info("数据治理定时清理完成: deletedRows=%s dryRun=%s", deleted, False)
            return result
        except Exception as exc:  # noqa: BLE001
            logger.warning("数据治理定时清理失败", exc_info=True)
            self._record_event(
                "failed",
                "gov_cleanup_schedule_failed",
                "data-governance-cleanup-scheduler",
                CLEANUP_JOB,
                str(exc),
            )
            return None
        finally:
            self._release_lock(lease)

    def run_scheduled_snapshot(self) -> dict[str, Any] | None:
        if not self.settings.relay_governance_snapshot_enabled:
            return None
        lease = self._try_lock(SNAPSHOT_JOB, 300_000)
        if lease is None:
            logger.debug("其他实例正在生成治理快照，本实例跳过")
            return None
        try:
            try:
                snapshot = self.snapshots.create_snapshot("SCHEDULED")
            except Exception as exc:  # noqa: BLE001
                logger.warning("生成治理快照失败", exc_info=True)
                self._record_event(
                    "failed",
                    "gov_snapshot_create_failed",
                    "governance-snapshot-scheduler",
                    SNAPSHOT_JOB,
                    str(exc),
                )
                return None
            self._audit(
                "governance.snapshot.auto_create",
                "GOVERNANCE_SNAPSHOT",
                snapshot["id"],
                {
                    "triggerType": snapshot.get("triggerType"),
                    "datasetCount": snapshot.get("datasetCount"),
                    "totalRows": snapshot.get("totalRows"),
                    "eligibleRows": snapshot.get("eligibleRows"),
                    "archiveStatus": snapshot.get("archiveStatus"),
                    "archiveTarget": snapshot.get("archiveTarget"),
                    "archiveLocation": snapshot.get("archiveLocation"),
                    "payloadHash": snapshot.get("payloadHash"),
                    "payloadSizeBytes": snapshot.get("payloadSizeBytes"),
                },
            )
            if str(snapshot.get("archiveStatus") or "").upper() == "FAILED":
                self._record_event(
                    "degraded",
                    "gov_snapshot_archive_failed",
                    "governance-snapshot-scheduler",
                    SNAPSHOT_JOB,
                    snapshot.get("archiveError"),
                )
            return snapshot
        except Exception as exc:  # noqa: BLE001
            logger.warning("治理快照定时任务失败", exc_info=True)
            self._record_event(
                "failed",
                "gov_snapshot_schedule_failed",
                "governance-snapshot-scheduler",
                SNAPSHOT_JOB,
                str(exc),
            )
            return None
        finally:
            self._release_lock(lease)

    def run_scheduled_archive_verification(self) -> list[dict[str, Any]] | None:
        if not self.settings.relay_governance_verification_enabled:
            return None
        lease = self._try_lock(VERIFICATION_JOB, 300_000)
        if lease is None:
            logger.debug("其他实例正在校验治理归档对象，本实例跳过")
            return None
        try:
            try:
                results = self.snapshots.verify_batch(
                    int(self.settings.relay_governance_verification_batch_size),
                    restore=bool(self.settings.relay_governance_restore_verification_enabled),
                )
            except Exception as exc:  # noqa: BLE001
                logger.warning("治理归档对象定时校验失败", exc_info=True)
                self._record_event(
                    "failed",
                    "gov_archive_verify_job_failed",
                    "governance-archive-verification-scheduler",
                    VERIFICATION_JOB,
                    str(exc),
                )
                return None
            if not results:
                return []
            healthy = sum(1 for item in results if item.get("status") == "VERIFIED")
            failed = len(results) - healthy
            restore_requested = bool(self.settings.relay_governance_restore_verification_enabled)
            restore_healthy = sum(
                1
                for item in results
                if item.get("restoreRequested") and item.get("restoreVerified")
            )
            self._audit(
                "governance.archive_objects.verify_batch",
                "GOVERNANCE_ARCHIVE_OBJECT",
                "batch",
                {
                    "job": VERIFICATION_JOB,
                    "processed": len(results),
                    "healthy": healthy,
                    "failed": failed,
                    "restoreRequested": restore_requested,
                    "restoreHealthy": restore_healthy,
                },
            )
            if failed > 0 or (restore_requested and restore_healthy < len(results)):
                self._record_event(
                    "degraded",
                    "gov_archive_verify_failed",
                    "governance-archive-verification-scheduler",
                    VERIFICATION_JOB,
                    f"processed={len(results)},healthy={healthy},failed={failed},"
                    f"restoreHealthy={restore_healthy}",
                )
            return results
        except Exception as exc:  # noqa: BLE001
            logger.warning("治理归档对象定时校验任务失败", exc_info=True)
            self._record_event(
                "failed",
                "gov_archive_verify_job_failed",
                "governance-archive-verification-scheduler",
                VERIFICATION_JOB,
                str(exc),
            )
            return None
        finally:
            self._release_lock(lease)

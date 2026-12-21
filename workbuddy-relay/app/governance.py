from __future__ import annotations

import csv
import hashlib
import hmac
import html
import io
import json
import logging
import threading
import uuid
from dataclasses import dataclass
from datetime import UTC, date, datetime, timedelta
from pathlib import Path
from typing import Any
from urllib.parse import quote, urlsplit
from zoneinfo import ZoneInfo

import httpx
from sqlalchemy import delete, select, text, update

from .config import Settings
from .db import (
    GOVERNANCE_ARCHIVE_OBJECTS,
    GOVERNANCE_REPORT_SNAPSHOTS,
    RELAY_LOCKS,
    Database,
    utc_now_ms,
)
from .errors import ApiError

logger = logging.getLogger(__name__)

STATUS_UNVERIFIED = "UNVERIFIED"
STATUS_VERIFIED = "VERIFIED"
STATUS_MISSING = "MISSING"
STATUS_CORRUPTED = "CORRUPTED"
STATUS_FAILED = "FAILED"
MAX_ERROR_LENGTH = 512
MAX_LIST_SIZE = 100
DEFAULT_EXPORT_LIMIT = 10_000
MAX_EXPORT_LIMIT = 100_000


@dataclass(frozen=True)
class DatasetDef:
    dataset: str
    table: str
    time_column: str
    date_only: bool
    retention_attr: str
    export_columns: tuple[str, ...]


DATASETS: tuple[DatasetDef, ...] = (
    DatasetDef(
        "audit",
        "management_audit",
        "created_at",
        False,
        "relay_governance_audit_retention_days",
        (
            "id",
            "actor_user_id",
            "actor_api_key_id",
            "action",
            "target_type",
            "target_id",
            "detail_json",
            "created_at",
        ),
    ),
    DatasetDef(
        "switch",
        "model_switches",
        "switch_time",
        False,
        "relay_governance_switch_retention_days",
        (
            "id",
            "switch_time",
            "session_id",
            "from_model",
            "to_model",
            "reason",
            "status",
            "user_id",
            "api_key_id",
            "upstream_status",
            "error_type",
            "error_message",
            "backoff_millis",
            "retry_count",
        ),
    ),
    DatasetDef(
        "traffic",
        "model_traffic_daily",
        "date",
        True,
        "relay_governance_traffic_retention_days",
        (
            "id",
            "model_id",
            "date",
            "attempts",
            "successes",
            "failures",
            "rate_limited",
            "region_blocked",
            "timeouts",
            "total_latency_millis",
            "max_latency_millis",
            "last_updated_at",
        ),
    ),
    DatasetDef(
        "traffic_breakdown",
        "model_traffic_breakdown_daily",
        "date",
        True,
        "relay_governance_traffic_breakdown_retention_days",
        (
            "id",
            "model_id",
            "pool",
            "request_type",
            "date",
            "attempts",
            "successes",
            "failures",
            "rate_limited",
            "region_blocked",
            "timeouts",
            "total_latency_millis",
            "max_latency_millis",
            "last_updated_at",
        ),
    ),
    DatasetDef(
        "traffic_hourly",
        "model_traffic_hourly",
        "hour_start",
        False,
        "relay_governance_traffic_hourly_retention_days",
        (
            "id",
            "model_id",
            "pool",
            "request_type",
            "hour_start",
            "attempts",
            "successes",
            "failures",
            "rate_limited",
            "region_blocked",
            "timeouts",
            "total_latency_millis",
            "max_latency_millis",
            "prompt_tokens",
            "completion_tokens",
            "total_tokens",
            "usage_samples",
            "total_cost_usd",
            "latency_le_100",
            "latency_le_250",
            "latency_le_500",
            "latency_le_1000",
            "latency_le_2000",
            "latency_le_5000",
            "latency_le_10000",
            "latency_le_30000",
            "latency_le_60000",
            "latency_gt_60000",
            "last_updated_at",
        ),
    ),
    DatasetDef(
        "quota",
        "api_key_quotas",
        "date",
        True,
        "relay_governance_quota_retention_days",
        (
            "id",
            "api_key_id",
            "model_id",
            "date",
            "used_tokens",
            "token_limit",
            "request_window_used",
            "request_window_limit",
        ),
    ),
    DatasetDef(
        "operations_event",
        "operational_events",
        "occurred_at",
        False,
        "relay_governance_operation_event_retention_days",
        ("id", "event_type", "status", "source", "details_json", "occurred_at", "recorded_at"),
    ),
    DatasetDef(
        "operations_metrics",
        "operational_metrics_daily",
        "date",
        True,
        "relay_governance_operation_metrics_retention_days",
        (
            "id",
            "date",
            "entry_requests",
            "rate_limited",
            "queue_rejected",
            "chat_requests",
            "chat_failures",
            "upstream_attempts",
            "upstream_failures",
            "switches",
            "cooldowns",
            "backoffs",
            "last_updated_at",
        ),
    ),
    DatasetDef(
        "archived_session",
        "archived_sessions",
        "archived_at",
        False,
        "relay_governance_archived_session_retention_days",
        (
            "id",
            "user_id",
            "api_key_id",
            "title",
            "current_model",
            "messages_json",
            "message_count",
            "created_at",
            "updated_at",
            "expires_at",
            "archived_at",
        ),
    ),
    DatasetDef(
        "governance_snapshot",
        "governance_report_snapshots",
        "generated_at",
        False,
        "relay_governance_snapshot_retention_days",
        (
            "id",
            "generated_at",
            "trigger_type",
            "window_days",
            "horizon_days",
            "hourly_days",
            "hourly_horizon_hours",
            "dataset_count",
            "total_rows",
            "eligible_rows",
            "archive_status",
            "archive_target",
            "archive_location",
            "archive_error",
            "payload_hash",
            "payload_size_bytes",
            "created_at",
        ),
    ),
)
DATASET_MAP = {dataset.dataset: dataset for dataset in DATASETS}


def _sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _truncate(value: str | None, limit: int = MAX_ERROR_LENGTH) -> str | None:
    if value is None:
        return None
    return value if len(value) <= limit else value[:limit]


class GovernanceService:
    """数据治理：十类数据集报表、分批清理（dry-run / 批次保护）、趋势与 CSV/JSONL 导出。"""

    def __init__(
        self,
        database: Database,
        settings: Settings,
        locks: Any | None = None,
        capacity: Any | None = None,
    ) -> None:
        self.database = database
        self.settings = settings
        self.locks = locks
        self.capacity = capacity
        self._cleanup_lock = threading.Lock()

    # ------------------------------------------------------------------ helpers
    def _tz(self) -> ZoneInfo:
        return ZoneInfo(self.settings.business_timezone)

    def _now_local(self) -> datetime:
        return datetime.now(self._tz())

    def _iso(self, epoch_ms: int | None) -> str | None:
        if epoch_ms is None:
            return None
        value = datetime.fromtimestamp(epoch_ms / 1000, tz=self._tz()).replace(tzinfo=None)
        return value.isoformat(timespec="seconds")

    def _retention_days(self, dataset: DatasetDef) -> int:
        return max(0, int(getattr(self.settings, dataset.retention_attr)))

    def _cutoff_value(self, dataset: DatasetDef, days: int, now: datetime) -> Any:
        if dataset.date_only:
            return (now.date() - timedelta(days=days)).isoformat()
        return int((now - timedelta(days=days)).timestamp() * 1000)

    def _cutoff_text(self, dataset: DatasetDef, days: int, now: datetime) -> str:
        if dataset.date_only:
            return (now.date() - timedelta(days=days)).isoformat()
        value = (now - timedelta(days=days)).replace(tzinfo=None)
        return value.isoformat(timespec="seconds")

    @staticmethod
    def _format_db_value(dataset: DatasetDef, value: Any) -> Any:
        if value is None:
            return None
        if isinstance(value, bool):
            return value
        if (
            isinstance(value, int)
            and not dataset.date_only
            and dataset.time_column
            in (
                "created_at",
                "switch_time",
                "hour_start",
                "occurred_at",
                "recorded_at",
                "archived_at",
                "generated_at",
                "updated_at",
            )
        ):
            return None  # timestamp formatting is handled by caller
        return value

    def _format_ts(self, epoch_ms: int) -> str:
        return (
            datetime.fromtimestamp(epoch_ms / 1000, tz=self._tz())
            .replace(tzinfo=None)
            .isoformat(timespec="seconds")
        )

    # ------------------------------------------------------------------- report
    def _snapshot(self, dataset: DatasetDef, now: datetime) -> dict[str, Any]:
        retention = self._retention_days(dataset)
        with self.database.engine.connect() as conn:
            total = int(
                conn.execute(text(f"SELECT COUNT(*) FROM {dataset.table}")).scalar_one() or 0
            )
            eligible = 0
            if retention > 0:
                eligible = int(
                    conn.execute(
                        text(
                            f"SELECT COUNT(*) FROM {dataset.table} "
                            f"WHERE {dataset.time_column} < :cutoff"
                        ),
                        {"cutoff": self._cutoff_value(dataset, retention, now)},
                    ).scalar_one()
                    or 0
                )
            row = conn.execute(
                text(
                    f"SELECT MIN({dataset.time_column}), MAX({dataset.time_column}) "
                    f"FROM {dataset.table}"
                )
            ).first()
        oldest, newest = (row[0], row[1]) if row else (None, None)
        if not dataset.date_only:
            oldest = self._iso(oldest) if oldest is not None else None
            newest = self._iso(newest) if newest is not None else None
        return {
            "dataset": dataset.dataset,
            "tableName": dataset.table,
            "retentionDays": retention,
            "totalRows": total,
            "eligibleRows": eligible,
            "cutoff": self._cutoff_text(dataset, retention, now) if retention > 0 else None,
            "oldestValue": oldest,
            "newestValue": newest,
            "status": "active" if retention > 0 else "disabled",
        }

    def _grouped(self, sql: str) -> dict[str, int]:
        with self.database.engine.connect() as conn:
            rows = conn.execute(text(sql)).all()
        return {(str(row[0]) if row[0] is not None else "unknown"): int(row[1]) for row in rows}

    def report(self) -> dict[str, Any]:
        now = self._now_local()
        datasets = [self._snapshot(dataset, now) for dataset in DATASETS]
        audit_by_action = self._grouped(
            "SELECT action, COUNT(*) FROM management_audit GROUP BY action ORDER BY COUNT(*) DESC"
        )
        switches_by_reason = self._grouped(
            "SELECT reason, COUNT(*) FROM model_switches GROUP BY reason ORDER BY COUNT(*) DESC"
        )
        switches_by_status = self._grouped(
            "SELECT status, COUNT(*) FROM model_switches GROUP BY status ORDER BY COUNT(*) DESC"
        )
        archived_by_model = self._grouped(
            "SELECT current_model, COUNT(*) FROM archived_sessions "
            "GROUP BY current_model ORDER BY COUNT(*) DESC"
        )
        with self.database.engine.connect() as conn:
            traffic_rows = conn.execute(
                text(
                    "SELECT model_id, COALESCE(SUM(attempts),0), COALESCE(SUM(successes),0), "
                    "COALESCE(SUM(failures),0), COALESCE(SUM(rate_limited),0), "
                    "COALESCE(SUM(total_latency_millis),0) FROM model_traffic_daily "
                    "GROUP BY model_id ORDER BY COALESCE(SUM(attempts),0) DESC"
                )
            ).all()
            quota_row = conn.execute(
                text(
                    "SELECT COUNT(*), COALESCE(SUM(used_tokens),0), "
                    "COALESCE(SUM(request_window_used),0) FROM api_key_quotas"
                )
            ).first()
            archive_row = conn.execute(
                text(
                    "SELECT COUNT(*), COALESCE(SUM(message_count),0), MIN(archived_at), "
                    "MAX(archived_at) FROM archived_sessions"
                )
            ).first()
        traffic = []
        for row in traffic_rows:
            attempts = int(row[1] or 0)
            latency = int(row[5] or 0)
            traffic.append(
                {
                    "modelId": row[0],
                    "attempts": attempts,
                    "successes": int(row[2] or 0),
                    "failures": int(row[3] or 0),
                    "rateLimited": int(row[4] or 0),
                    "totalLatencyMillis": latency,
                    "averageLatencyMillis": round(latency / attempts, 4) if attempts else 0.0,
                }
            )
        quota_rows = int(quota_row[0] or 0) if quota_row else 0
        quota_tokens = int(quota_row[1] or 0) if quota_row else 0
        quota_requests = int(quota_row[2] or 0) if quota_row else 0
        archived_sessions = int(archive_row[0] or 0) if archive_row else 0
        archived_messages = int(archive_row[1] or 0) if archive_row else 0
        archived_oldest = self._iso(archive_row[2]) if archive_row and archive_row[2] else None
        archived_newest = self._iso(archive_row[3]) if archive_row and archive_row[3] else None
        return {
            "generatedAt": now.replace(tzinfo=None).isoformat(timespec="seconds"),
            "datasets": datasets,
            "auditByAction": audit_by_action,
            "switchesByReason": switches_by_reason,
            "switchesByStatus": switches_by_status,
            "trafficByModel": traffic,
            "quotaRows": quota_rows,
            "quotaTokens": quota_tokens,
            "quotaRequests": quota_requests,
            "archivedSessions": archived_sessions,
            "archivedMessages": archived_messages,
            "archivedOldestAt": archived_oldest,
            "archivedNewestAt": archived_newest,
            "archivedByModel": archived_by_model,
        }

    # ------------------------------------------------------------------ cleanup
    def _count_eligible(self, dataset: DatasetDef, cutoff: Any) -> int:
        with self.database.engine.connect() as conn:
            value = conn.execute(
                text(f"SELECT COUNT(*) FROM {dataset.table} WHERE {dataset.time_column} < :cutoff"),
                {"cutoff": cutoff},
            ).scalar_one()
        return int(value or 0)

    def _delete_batch(self, dataset: DatasetDef, cutoff: Any, batch_size: int) -> int:
        with self.database.engine.begin() as conn:
            result = conn.execute(
                text(
                    f"DELETE FROM {dataset.table} WHERE id IN (SELECT id FROM {dataset.table} "
                    f"WHERE {dataset.time_column} < :cutoff LIMIT :batch_size)"
                ),
                {"cutoff": cutoff, "batch_size": batch_size},
            )
        return max(0, int(result.rowcount or 0))

    def scheduled_cleanup(self) -> dict[str, Any] | None:
        if not self.settings.relay_governance_enabled:
            return None
        if self.locks is None:
            return self._execute_cleanup(False)
        lease = self.locks.try_acquire("data-governance-cleanup", 60_000)
        if lease is None:
            return None
        try:
            return self._execute_cleanup(False)
        finally:
            with self.database.engine.begin() as conn:
                conn.execute(
                    delete(RELAY_LOCKS).where(
                        RELAY_LOCKS.c.lock_key == lease.lock_key,
                        RELAY_LOCKS.c.owner_id == lease.owner_id,
                    )
                )

    def cleanup(self, dry_run: bool = True) -> dict[str, Any]:
        if not dry_run and self.locks is not None:
            lease = self.locks.try_acquire("data-governance-cleanup", 60_000)
            if lease is None:
                raise ApiError.conflict("数据治理清理任务正在执行")
            try:
                return self._execute_cleanup(False)
            finally:
                with self.database.engine.begin() as conn:
                    conn.execute(
                        delete(RELAY_LOCKS).where(
                            RELAY_LOCKS.c.lock_key == lease.lock_key,
                            RELAY_LOCKS.c.owner_id == lease.owner_id,
                        )
                    )
        return self._execute_cleanup(bool(dry_run))

    def _execute_cleanup(self, dry_run: bool) -> dict[str, Any]:
        started = self._now_local()
        batch_size = max(1, int(self.settings.relay_governance_batch_size))
        max_batches = max(1, int(self.settings.relay_governance_max_batches))
        results: list[dict[str, Any]] = []
        for dataset in DATASETS:
            retention = self._retention_days(dataset)
            if retention <= 0:
                results.append(
                    {
                        "dataset": dataset.dataset,
                        "tableName": dataset.table,
                        "retentionDays": retention,
                        "cutoff": None,
                        "eligibleRows": 0,
                        "deletedRows": 0,
                        "batches": 0,
                        "truncated": False,
                        "status": "disabled",
                    }
                )
                continue
            cutoff = self._cutoff_value(dataset, retention, started)
            cutoff_text = self._cutoff_text(dataset, retention, started)
            eligible = self._count_eligible(dataset, cutoff)
            if dry_run:
                results.append(
                    {
                        "dataset": dataset.dataset,
                        "tableName": dataset.table,
                        "retentionDays": retention,
                        "cutoff": cutoff_text,
                        "eligibleRows": eligible,
                        "deletedRows": 0,
                        "batches": 0,
                        "truncated": False,
                        "status": "dry_run",
                    }
                )
                continue
            deleted = 0
            batches = 0
            truncated = False
            with self._cleanup_lock:
                while batches < max_batches:
                    changed = self._delete_batch(dataset, cutoff, batch_size)
                    batches += 1
                    deleted += changed
                    if changed < batch_size:
                        break
                    if batches >= max_batches:
                        truncated = self._count_eligible(dataset, cutoff) > 0
            if deleted > 0:
                logger.info(
                    "数据治理清理完成: dataset=%s retentionDays=%s deleted=%s "
                    "batches=%s truncated=%s",
                    dataset.dataset,
                    retention,
                    deleted,
                    batches,
                    truncated,
                )
            results.append(
                {
                    "dataset": dataset.dataset,
                    "tableName": dataset.table,
                    "retentionDays": retention,
                    "cutoff": cutoff_text,
                    "eligibleRows": eligible,
                    "deletedRows": deleted,
                    "batches": batches,
                    "truncated": truncated,
                    "status": "truncated" if truncated else "completed",
                }
            )
        finished = self._now_local()
        return {
            "startedAt": started.replace(tzinfo=None).isoformat(timespec="seconds"),
            "finishedAt": finished.replace(tzinfo=None).isoformat(timespec="seconds"),
            "dryRun": dry_run,
            "datasets": results,
        }

    # -------------------------------------------------------------------- trend
    def trend(self, days: int = 14, horizon_days: int | None = None) -> dict[str, Any]:
        if days < 1 or days > 90:
            raise ApiError.bad_request("days 必须在 1 到 90 之间")
        today = self._now_local().date()
        current_start = today - timedelta(days=days - 1)
        previous_start = current_start - timedelta(days=days)
        start = previous_start
        buckets: dict[str, dict[str, int]] = {}
        cursor = previous_start
        while cursor <= today:
            buckets[cursor.isoformat()] = {
                "auditCount": 0,
                "switchCount": 0,
                "trafficAttempts": 0,
                "trafficFailures": 0,
                "trafficRateLimited": 0,
                "trafficTokens": 0,
                "quotaRequests": 0,
                "operationalRequests": 0,
                "operationalFailures": 0,
                "operationalQueueRejected": 0,
                "operationalSwitches": 0,
                "eventTotal": 0,
                "eventFailed": 0,
                "archivedCount": 0,
            }
            cursor += timedelta(days=1)
        tz = self._tz()
        start_ts = int(datetime.combine(start, datetime.min.time(), tzinfo=tz).timestamp() * 1000)
        end_day = today + timedelta(days=1)
        end_ts = int(datetime.combine(end_day, datetime.min.time(), tzinfo=tz).timestamp() * 1000)

        def day_of(epoch_ms: Any) -> str:
            return datetime.fromtimestamp(int(epoch_ms) / 1000, tz=self._tz()).date().isoformat()

        with self.database.engine.connect() as conn:
            for (ts,) in conn.execute(
                text(
                    "SELECT created_at FROM management_audit "
                    "WHERE created_at >= :a AND created_at < :b"
                ),
                {"a": start_ts, "b": end_ts},
            ):
                key = day_of(ts)
                if key in buckets:
                    buckets[key]["auditCount"] += 1
            for (ts,) in conn.execute(
                text(
                    "SELECT switch_time FROM model_switches "
                    "WHERE switch_time >= :a AND switch_time < :b"
                ),
                {"a": start_ts, "b": end_ts},
            ):
                key = day_of(ts)
                if key in buckets:
                    buckets[key]["switchCount"] += 1
            for (ts,) in conn.execute(
                text(
                    "SELECT archived_at FROM archived_sessions "
                    "WHERE archived_at >= :a AND archived_at < :b"
                ),
                {"a": start_ts, "b": end_ts},
            ):
                key = day_of(ts)
                if key in buckets:
                    buckets[key]["archivedCount"] += 1
            for ts, status in conn.execute(
                text(
                    "SELECT occurred_at, status FROM operational_events "
                    "WHERE occurred_at >= :a AND occurred_at < :b"
                ),
                {"a": start_ts, "b": end_ts},
            ):
                key = day_of(ts)
                if key in buckets:
                    buckets[key]["eventTotal"] += 1
                    if str(status).lower() == "failed":
                        buckets[key]["eventFailed"] += 1
            for row in conn.execute(
                text(
                    "SELECT date, COALESCE(SUM(attempts),0), COALESCE(SUM(failures),0), "
                    "COALESCE(SUM(rate_limited),0) FROM model_traffic_daily "
                    "WHERE date >= :a AND date <= :b GROUP BY date"
                ),
                {"a": start.isoformat(), "b": today.isoformat()},
            ):
                key = str(row[0])
                if key in buckets:
                    buckets[key]["trafficAttempts"] += int(row[1] or 0)
                    buckets[key]["trafficFailures"] += int(row[2] or 0)
                    buckets[key]["trafficRateLimited"] += int(row[3] or 0)
            for row in conn.execute(
                text(
                    "SELECT date, COALESCE(SUM(used_tokens),0), "
                    "COALESCE(SUM(request_window_used),0) "
                    "FROM api_key_quotas WHERE date >= :a AND date <= :b GROUP BY date"
                ),
                {"a": start.isoformat(), "b": today.isoformat()},
            ):
                key = str(row[0])
                if key in buckets:
                    buckets[key]["trafficTokens"] += int(row[1] or 0)
                    buckets[key]["quotaRequests"] += int(row[2] or 0)
            for row in conn.execute(
                text(
                    "SELECT date, entry_requests, chat_failures, queue_rejected, switches "
                    "FROM operational_metrics_daily WHERE date >= :a AND date <= :b"
                ),
                {"a": start.isoformat(), "b": today.isoformat()},
            ):
                key = str(row[0])
                if key in buckets:
                    buckets[key]["operationalRequests"] += int(row[1] or 0)
                    buckets[key]["operationalFailures"] += int(row[2] or 0)
                    buckets[key]["operationalQueueRejected"] += int(row[3] or 0)
                    buckets[key]["operationalSwitches"] += int(row[4] or 0)

        def points(first: date, last: date) -> list[dict[str, Any]]:
            result = []
            cursor = first
            while cursor <= last:
                key = cursor.isoformat()
                result.append({"date": key, **buckets[key]})
                cursor += timedelta(days=1)
            return result

        current_points = points(current_start, today)
        previous_points = points(previous_start, current_start - timedelta(days=1))

        def total(items: list[dict[str, Any]], field: str) -> int:
            return int(sum(int(item[field]) for item in items))

        comparisons = []
        for metric in (
            "auditCount",
            "switchCount",
            "trafficAttempts",
            "trafficFailures",
            "trafficTokens",
            "operationalRequests",
            "operationalFailures",
            "eventTotal",
            "archivedCount",
        ):
            cur = total(current_points, metric)
            prev = total(previous_points, metric)
            if prev == 0:
                rate = 0.0 if cur == 0 else 1.0
            else:
                rate = round((cur - prev) / prev, 4)
            direction = "up" if cur > prev else ("down" if cur < prev else "flat")
            comparisons.append(
                {
                    "metric": metric,
                    "currentTotal": cur,
                    "previousTotal": prev,
                    "changeRate": rate,
                    "direction": direction,
                }
            )
        report = self.report()
        recommendations = []
        for item in report["datasets"]:
            total_rows = max(1, int(item["totalRows"]))
            share = round(int(item["eligibleRows"]) / total_rows, 4)
            current_days = int(item["retentionDays"])
            eligible_rows = int(item["eligibleRows"])
            recommended = current_days
            if current_days <= 0:
                action = "keep"
                reason = "permanent_retention"
            elif int(item["totalRows"]) == 0 or eligible_rows == 0:
                action = "keep"
                reason = "no_expired_rows"
            elif int(item["totalRows"]) >= 1_000 and share >= 0.25:
                recommended = max(30, int(current_days * 0.75))
                action = "reduce" if recommended < current_days else "cleanup_now"
                reason = (
                    "high_expired_share"
                    if recommended < current_days
                    else "minimum_retention_floor"
                )
            else:
                action = "cleanup_now"
                reason = "eligible_rows_present"
            recommendations.append(
                {
                    "dataset": item["dataset"],
                    "currentRetentionDays": current_days,
                    "recommendedRetentionDays": recommended,
                    "totalRows": item["totalRows"],
                    "eligibleRows": eligible_rows,
                    "eligibleShare": share,
                    "action": action,
                    "reason": reason,
                    "safetyNote": (
                        "变更前备份并先执行 cleanup dry-run；保留期不得短于所需审计/校准窗口"
                    ),
                }
            )
        forecast = None
        if self.capacity is not None:
            try:
                forecast = self.capacity.forecast(
                    days, horizon_days if horizon_days is not None else 7
                )
            except Exception:
                forecast = None
        return {
            "generatedAt": self._now_local().replace(tzinfo=None).isoformat(timespec="seconds"),
            "days": days,
            "currentPeriodStart": current_start.isoformat(),
            "currentPeriodEnd": today.isoformat(),
            "currentPeriod": current_points,
            "previousPeriod": previous_points,
            "comparisons": comparisons,
            "retentionRecommendations": recommendations,
            "capacityForecast": forecast,
            "horizonDays": horizon_days if horizon_days is not None else 7,
        }

    # ------------------------------------------------------------------- export
    @staticmethod
    def _parse_date(raw: str | None, fallback: date, field: str) -> date:
        if raw is None or not str(raw).strip():
            return fallback
        try:
            return date.fromisoformat(str(raw).strip())
        except ValueError as exc:
            raise ApiError.bad_request(f"{field} 必须为 ISO-8601 日期") from exc

    def export(
        self,
        raw_dataset: str,
        from_raw: str | None,
        to_raw: str | None,
        limit: int | None,
        raw_format: str,
    ) -> tuple[int, bytes, str]:
        to_date = self._parse_date(to_raw, self._now_local().date(), "to")
        from_date = self._parse_date(from_raw, to_date - timedelta(days=29), "from")
        if from_date > to_date:
            raise ApiError.bad_request("from 不能晚于 to")
        dataset = DATASET_MAP.get(str(raw_dataset or "").strip().lower())
        if dataset is None:
            raise ApiError.bad_request("dataset 不合法")
        export_limit = DEFAULT_EXPORT_LIMIT if limit is None or limit <= 0 else limit
        if export_limit > MAX_EXPORT_LIMIT:
            raise ApiError.bad_request("limit 不能超过 100000")
        fmt = str(raw_format or "csv").strip().lower()
        if fmt not in ("csv", "jsonl"):
            raise ApiError.bad_request("format 仅支持 csv 或 jsonl")
        if dataset.date_only:
            start_value: Any = from_date.isoformat()
            end_value: Any = (to_date + timedelta(days=1)).isoformat()
        else:
            tz = self._tz()
            start_dt = datetime.combine(from_date, datetime.min.time(), tzinfo=tz)
            end_dt = datetime.combine(to_date + timedelta(days=1), datetime.min.time(), tzinfo=tz)
            start_value = int(start_dt.timestamp() * 1000)
            end_value = int(end_dt.timestamp() * 1000)
        columns = ", ".join(dataset.export_columns)
        with self.database.engine.connect() as conn:
            rows = conn.execute(
                text(
                    f"SELECT {columns} FROM {dataset.table} WHERE {dataset.time_column} >= :start "
                    f"AND {dataset.time_column} < :end "
                    f"ORDER BY {dataset.time_column}, id LIMIT :limit"
                ),
                {"start": start_value, "end": end_value, "limit": export_limit},
            ).all()
        ts_columns = {
            "created_at",
            "switch_time",
            "hour_start",
            "occurred_at",
            "recorded_at",
            "archived_at",
            "generated_at",
            "updated_at",
            "last_updated_at",
        }

        def format_value(column: str, value: Any) -> Any:
            if value is None:
                return None
            if not dataset.date_only and column in ts_columns and isinstance(value, int):
                return self._format_ts(value)
            return value

        buffer = io.StringIO()
        if fmt == "csv":
            writer = csv.writer(buffer, lineterminator="\n")
            writer.writerow(list(dataset.export_columns))
            for row in rows:
                writer.writerow(
                    [
                        "" if value is None else value
                        for value in (
                            format_value(col, row[i])
                            for i, col in enumerate(dataset.export_columns)
                        )
                    ]
                )
        else:
            for row in rows:
                item = {
                    col: format_value(col, row[i]) for i, col in enumerate(dataset.export_columns)
                }
                buffer.write(json.dumps(item, ensure_ascii=False, separators=(",", ":")) + "\n")
        return len(rows), buffer.getvalue().encode("utf-8"), fmt


# --------------------------------------------------------------------- archive S3


def _hmac_sha256(key: bytes, message: str) -> bytes:
    return hmac.new(key, message.encode("utf-8"), hashlib.sha256).digest()


def _signed_s3_request(
    method: str,
    settings: Settings,
    object_key: str,
    body: bytes | None = None,
) -> tuple[str, dict[str, str], bytes | None]:
    endpoint = settings.governance_s3_endpoint.strip().rstrip("/")
    bucket = settings.governance_s3_bucket.strip()
    access_key = settings.governance_s3_access_key.strip()
    secret_key = settings.governance_s3_secret_key.strip()
    region = settings.governance_s3_region.strip() or "us-east-1"
    encoded_key = quote(object_key, safe="/~-._")
    parsed = urlsplit(endpoint)
    host = parsed.netloc
    if settings.relay_governance_s3_path_style:
        canonical_path = f"/{bucket}/{encoded_key}"
    else:
        canonical_path = f"/{encoded_key}"
    url = f"{parsed.scheme}://{host}{canonical_path}"
    payload = body if body is not None else b""
    payload_hash = _sha256_hex(payload)
    amz_date = datetime.now(UTC).strftime("%Y%m%dT%H%M%SZ")
    day = amz_date[:8]
    headers: dict[str, str] = {
        "host": host,
        "x-amz-content-sha256": payload_hash,
        "x-amz-date": amz_date,
    }
    if method == "PUT":
        headers["content-type"] = "application/json; charset=utf-8"
    session_token = settings.governance_s3_session_token.strip()
    if session_token:
        headers["x-amz-security-token"] = session_token
    sorted_keys = sorted(headers)
    canonical_headers = "".join(f"{key}:{' '.join(headers[key].split())}\n" for key in sorted_keys)
    signed_headers = ";".join(sorted_keys)
    canonical_request = (
        f"{method}\n{canonical_path}\n\n{canonical_headers}\n{signed_headers}\n{payload_hash}"
    )
    scope = f"{day}/{region}/s3/aws4_request"
    string_to_sign = (
        f"AWS4-HMAC-SHA256\n{amz_date}\n{scope}\n{_sha256_hex(canonical_request.encode('utf-8'))}"
    )
    k_date = _hmac_sha256(("AWS4" + secret_key).encode("utf-8"), day)
    k_region = _hmac_sha256(k_date, region)
    k_service = _hmac_sha256(k_region, "s3")
    k_signing = _hmac_sha256(k_service, "aws4_request")
    signature = hmac.new(k_signing, string_to_sign.encode("utf-8"), hashlib.sha256).hexdigest()
    authorization = (
        f"AWS4-HMAC-SHA256 Credential={access_key}/{scope}, "
        f"SignedHeaders={signed_headers}, Signature={signature}"
    )
    request_headers = {key: value for key, value in headers.items() if key != "host"}
    request_headers["Authorization"] = authorization
    return url, request_headers, body if method == "PUT" else None


class _ArchiveObjectMissing(Exception):
    pass


class SnapshotArchiveService:
    """治理快照、差异、HTML 可视化与本地/S3 归档对象校验（WP-4）。"""

    def __init__(
        self,
        database: Database,
        settings: Settings,
        governance: GovernanceService,
    ) -> None:
        self.database = database
        self.settings = settings
        self.governance = governance

    # ------------------------------------------------------------------ helpers
    def _tz(self) -> ZoneInfo:
        return ZoneInfo(self.settings.business_timezone)

    def _iso(self, epoch_ms: int | None) -> str | None:
        if epoch_ms is None:
            return None
        value = datetime.fromtimestamp(epoch_ms / 1000, tz=self._tz()).replace(tzinfo=None)
        return value.isoformat(timespec="seconds")

    def _archive_mode(self) -> str:
        return (self.settings.relay_governance_archive_mode or "").strip().lower()

    def _local_directory(self) -> Path:
        configured = self.settings.relay_governance_archive_local_directory.strip()
        if configured:
            return Path(configured).resolve()
        return self.governance.settings.local_archive_directory()

    def _s3_configured(self) -> tuple[bool, str | None]:
        checks = (
            ("s3Endpoint", self.settings.governance_s3_endpoint),
            ("s3Bucket", self.settings.governance_s3_bucket),
            ("s3AccessKey", self.settings.governance_s3_access_key),
            ("s3SecretKey", self.settings.governance_s3_secret_key),
        )
        for name, value in checks:
            if not value.strip():
                return False, f"{name} 未配置"
        return True, None

    @staticmethod
    def _snapshot_response(row: Any, payload: Any | None = None) -> dict[str, Any]:
        result = {
            "id": row["id"],
            "generatedAt": None,
            "triggerType": row["trigger_type"],
            "windowDays": int(row["window_days"]),
            "horizonDays": int(row["horizon_days"]),
            "hourlyDays": int(row["hourly_days"]),
            "hourlyHorizonHours": int(row["hourly_horizon_hours"]),
            "datasetCount": int(row["dataset_count"]),
            "totalRows": int(row["total_rows"]),
            "eligibleRows": int(row["eligible_rows"]),
            "archiveStatus": row["archive_status"],
            "archiveTarget": row["archive_target"],
            "archiveLocation": row["archive_location"],
            "archiveError": row["archive_error"],
            "payloadHash": row["payload_hash"],
            "payloadSizeBytes": int(row["payload_size_bytes"]),
            "createdAt": None,
        }
        return result

    def _row_to_snapshot(self, row: Any, payload: Any | None = None) -> dict[str, Any]:
        result = self._snapshot_response(row)
        result["generatedAt"] = self._iso(row["generated_at"])
        result["createdAt"] = self._iso(row["created_at"])
        if payload is not None:
            result["payload"] = payload
        return result

    def _get_row(self, snapshot_id: str) -> Any:
        with self.database.engine.connect() as conn:
            row = (
                conn.execute(
                    select(GOVERNANCE_REPORT_SNAPSHOTS).where(
                        GOVERNANCE_REPORT_SNAPSHOTS.c.id == snapshot_id
                    )
                )
                .mappings()
                .first()
            )
        if row is None:
            raise ApiError.not_found("快照不存在")
        return row

    # ---------------------------------------------------------------- snapshots
    def list_snapshots(self, limit: int | None = None) -> list[dict[str, Any]]:
        size = MAX_LIST_SIZE if limit is None or limit <= 0 else min(MAX_LIST_SIZE, int(limit))
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(GOVERNANCE_REPORT_SNAPSHOTS)
                    .order_by(GOVERNANCE_REPORT_SNAPSHOTS.c.generated_at.desc())
                    .limit(size)
                )
                .mappings()
                .all()
            )
        return [self._row_to_snapshot(row) for row in rows]

    def _archive_payload(self, snapshot: dict[str, Any], payload_json: str) -> dict[str, Any]:
        mode = self._archive_mode()
        if not mode or mode == "none":
            return {
                "status": "DISABLED",
                "target": "NONE",
                "location": None,
                "error": None,
                "objectKey": None,
                "bucket": None,
                "checksumSha256": None,
                "sizeBytes": 0,
            }
        if mode == "local":
            return self._archive_local(snapshot, payload_json)
        if mode == "s3":
            return self._archive_s3(snapshot, payload_json)
        return self._failed_archive(mode.upper(), f"不支持的归档模式: {mode}")

    @staticmethod
    def _failed_archive(target: str, message: str) -> dict[str, Any]:
        return {
            "status": "FAILED",
            "target": target,
            "location": None,
            "error": _truncate(message),
            "objectKey": None,
            "bucket": None,
            "checksumSha256": None,
            "sizeBytes": 0,
        }

    def _archive_local(self, snapshot: dict[str, Any], payload_json: str) -> dict[str, Any]:
        configured = self.settings.relay_governance_archive_local_directory.strip()
        if not configured and not str(self.governance.settings.local_archive_directory()):
            return self._failed_archive("LOCAL", "localDirectory 未配置")
        directory = self._local_directory()
        try:
            directory.mkdir(parents=True, exist_ok=True)
            file_name = f"governance-snapshot-{snapshot['id']}.json"
            target = (directory / file_name).resolve()
            if directory not in target.parents and target.parent != directory:
                return self._failed_archive("LOCAL", "归档路径越界")
            body = payload_json.encode("utf-8")
            target.write_bytes(body)
            return {
                "status": "ARCHIVED",
                "target": "LOCAL",
                "location": str(target),
                "error": None,
                "objectKey": file_name,
                "bucket": None,
                "checksumSha256": _sha256_hex(body),
                "sizeBytes": len(body),
            }
        except OSError as exc:
            return self._failed_archive("LOCAL", str(exc))

    def _archive_s3(self, snapshot: dict[str, Any], payload_json: str) -> dict[str, Any]:
        ok, error = self._s3_configured()
        if not ok:
            return self._failed_archive("S3", error or "S3 未配置")
        bucket = self.settings.governance_s3_bucket.strip()
        prefix = self.settings.governance_s3_prefix.strip().strip("/")
        object_key = (
            f"{prefix}/governance-snapshot-{snapshot['id']}.json"
            if prefix
            else (f"governance-snapshot-{snapshot['id']}.json")
        )
        body = payload_json.encode("utf-8")
        checksum = _sha256_hex(body)
        try:
            url, headers, payload = _signed_s3_request("PUT", self.settings, object_key, body)
            with httpx.Client(timeout=10.0, trust_env=False) as client:
                response = client.put(url, headers=headers, content=payload)
            if response.status_code >= 300:
                detail = (response.text or "")[:160]
                raise RuntimeError(f"S3 归档失败: HTTP {response.status_code} {detail}".strip())
        except Exception as exc:  # noqa: BLE001
            return self._failed_archive("S3", str(exc) or type(exc).__name__)
        return {
            "status": "ARCHIVED",
            "target": "S3",
            "location": f"s3://{bucket}/{object_key}",
            "error": None,
            "objectKey": object_key,
            "bucket": bucket,
            "checksumSha256": checksum,
            "sizeBytes": len(body),
        }

    def _record_archived(self, snapshot_id: str, payload_json: str, result: dict[str, Any]) -> None:
        if result.get("status") != "ARCHIVED":
            return
        target = str(result.get("target") or "").upper()
        location = result.get("location")
        if target not in ("LOCAL", "S3") or not location:
            return
        body = payload_json.encode("utf-8")
        checksum = result.get("checksumSha256") or _sha256_hex(body)
        size = max(0, int(result.get("sizeBytes") or len(body)))
        object_key = result.get("objectKey") or location
        object_id = _sha256_hex(f"{snapshot_id}|{target}|{location}".encode())
        now = utc_now_ms()
        retention = max(0, int(self.settings.relay_governance_lifecycle_retention_days))
        expires_at = (
            int((datetime.now(self._tz()) + timedelta(days=retention)).timestamp() * 1000)
            if retention > 0
            else None
        )
        if target == "S3":
            rule_id = (
                self.settings.relay_governance_s3_lifecycle_rule_id.strip()
                or "openrouter-relay-archive-lifecycle"
            )
            lifecycle_policy = (
                "s3-external-no-expiry" if retention <= 0 else f"s3-lifecycle:{rule_id}"
            )
        else:
            lifecycle_policy = "local-forever" if retention <= 0 else f"local-retain-{retention}d"
        table = GOVERNANCE_ARCHIVE_OBJECTS
        with self.database.engine.begin() as conn:
            existing = conn.execute(select(table).where(table.c.id == object_id)).mappings().first()
            if existing is None:
                conn.execute(
                    table.insert().values(
                        id=object_id,
                        snapshot_id=snapshot_id,
                        target=target,
                        location=location,
                        object_key=object_key,
                        bucket=result.get("bucket"),
                        checksum_sha256=checksum,
                        size_bytes=size,
                        verification_status=STATUS_UNVERIFIED,
                        verification_count=0,
                        restore_status=STATUS_UNVERIFIED,
                        restore_verification_count=0,
                        lifecycle_policy=lifecycle_policy,
                        lifecycle_retention_days=retention,
                        lifecycle_expires_at=expires_at,
                        archived_at=now,
                        created_at=now,
                        updated_at=now,
                    )
                )
            else:
                values: dict[str, Any] = {
                    "snapshot_id": snapshot_id,
                    "location": location,
                    "object_key": object_key,
                    "bucket": result.get("bucket"),
                    "checksum_sha256": checksum,
                    "size_bytes": size,
                    "lifecycle_policy": lifecycle_policy,
                    "lifecycle_retention_days": retention,
                    "lifecycle_expires_at": expires_at,
                    "updated_at": now,
                }
                if existing["checksum_sha256"] != checksum:
                    values.update(
                        {
                            "archived_at": now,
                            "verification_status": STATUS_UNVERIFIED,
                            "verification_method": None,
                            "last_verified_at": None,
                            "last_verification_error": None,
                            "restore_status": STATUS_UNVERIFIED,
                            "last_restore_verified_at": None,
                        }
                    )
                conn.execute(table.update().where(table.c.id == object_id).values(**values))

    def _save_archive_result(
        self, snapshot_id: str, payload_json: str, result: dict[str, Any]
    ) -> None:
        now = utc_now_ms()
        with self.database.engine.begin() as conn:
            conn.execute(
                update(GOVERNANCE_REPORT_SNAPSHOTS)
                .where(GOVERNANCE_REPORT_SNAPSHOTS.c.id == snapshot_id)
                .values(
                    archive_status=result["status"],
                    archive_target=result["target"],
                    archive_location=result["location"],
                    archive_error=_truncate(result.get("error")),
                    updated_at=now,
                )
            )
        self._record_archived(snapshot_id, payload_json, result)

    def create_snapshot(self, trigger_type: str = "MANUAL") -> dict[str, Any]:
        trigger = (trigger_type or "MANUAL").strip().upper() or "MANUAL"
        now = self.governance._now_local()
        report = self.governance.report()
        trend = self.governance.trend(
            int(self.settings.relay_governance_snapshot_window_days),
            int(self.settings.relay_governance_snapshot_horizon_days),
        )
        hourly_capacity = None
        capacity = getattr(self.governance, "capacity", None)
        if capacity is not None:
            try:
                hourly_capacity = capacity.hourly_report(
                    int(self.settings.relay_governance_snapshot_hourly_days),
                    int(self.settings.relay_governance_snapshot_hourly_horizon_hours),
                )
            except Exception:
                hourly_capacity = None
        payload = {
            "generatedAt": now.replace(tzinfo=None).isoformat(timespec="seconds"),
            "governanceReport": report,
            "trendReport": trend,
            "hourlyCapacity": hourly_capacity,
        }
        payload_json = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        payload_bytes = payload_json.encode("utf-8")
        snapshot_id = uuid.uuid4().hex
        now_ms = utc_now_ms()
        values = {
            "id": snapshot_id,
            "generated_at": now_ms,
            "trigger_type": trigger,
            "window_days": int(self.settings.relay_governance_snapshot_window_days),
            "horizon_days": int(self.settings.relay_governance_snapshot_horizon_days),
            "hourly_days": int(self.settings.relay_governance_snapshot_hourly_days),
            "hourly_horizon_hours": int(
                self.settings.relay_governance_snapshot_hourly_horizon_hours
            ),
            "dataset_count": len(report["datasets"]),
            "total_rows": sum(int(item["totalRows"]) for item in report["datasets"]),
            "eligible_rows": sum(int(item["eligibleRows"]) for item in report["datasets"]),
            "archive_status": "NOT_ARCHIVED",
            "payload_hash": _sha256_hex(payload_bytes),
            "payload_size_bytes": len(payload_bytes),
            "payload_json": payload_json,
            "created_at": now_ms,
            "updated_at": now_ms,
        }
        with self.database.engine.begin() as conn:
            conn.execute(GOVERNANCE_REPORT_SNAPSHOTS.insert().values(**values))
        result = self._archive_payload({"id": snapshot_id}, payload_json)
        self._save_archive_result(snapshot_id, payload_json, result)
        return self._row_to_snapshot(self._get_row(snapshot_id))

    def get_snapshot(self, snapshot_id: str) -> dict[str, Any]:
        return self._row_to_snapshot(self._get_row(snapshot_id))

    def snapshot_payload(self, snapshot_id: str) -> dict[str, Any]:
        row = self._get_row(snapshot_id)
        try:
            return json.loads(row["payload_json"])
        except ValueError:
            return {}

    def raw_payload_json(self, snapshot_id: str) -> str:
        return str(self._get_row(snapshot_id)["payload_json"])

    def archive_snapshot(self, snapshot_id: str) -> dict[str, Any]:
        row = self._get_row(snapshot_id)
        result = self._archive_payload({"id": snapshot_id}, row["payload_json"])
        self._save_archive_result(snapshot_id, row["payload_json"], result)
        return self._row_to_snapshot(self._get_row(snapshot_id))

    def diff_snapshots(self, from_id: str, to_id: str) -> dict[str, Any]:
        left = self.get_snapshot(from_id)
        right = self.get_snapshot(to_id)
        left_row = self._get_row(from_id)
        right_row = self._get_row(to_id)
        try:
            left_payload = json.loads(left_row["payload_json"])
            right_payload = json.loads(right_row["payload_json"])
        except ValueError:
            left_payload, right_payload = {}, {}
        left_report = left_payload.get("governanceReport") or {}
        right_report = right_payload.get("governanceReport") or {}

        def dataset_map(report: dict[str, Any]) -> dict[str, dict[str, Any]]:
            return {
                str(item.get("dataset")): item
                for item in (report.get("datasets") or [])
                if isinstance(item, dict)
            }

        left_datasets = dataset_map(left_report)
        right_datasets = dataset_map(right_report)

        def trend_sum(payload: dict[str, Any], field: str) -> int:
            report = payload.get("trendReport") or {}
            points = report.get("currentPeriod") or []
            return int(sum(int(p.get(field) or 0) for p in points if isinstance(p, dict)))

        datasets = []
        for name in list(left_datasets) + [k for k in right_datasets if k not in left_datasets]:
            l_item = left_datasets.get(name, {})
            r_item = right_datasets.get(name, {})
            datasets.append(
                {
                    "dataset": name,
                    "fromTotalRows": int(l_item.get("totalRows") or 0),
                    "toTotalRows": int(r_item.get("totalRows") or 0),
                    "totalRowsDelta": int(r_item.get("totalRows") or 0)
                    - int(l_item.get("totalRows") or 0),
                    "fromEligibleRows": int(l_item.get("eligibleRows") or 0),
                    "toEligibleRows": int(r_item.get("eligibleRows") or 0),
                    "eligibleRowsDelta": int(r_item.get("eligibleRows") or 0)
                    - int(l_item.get("eligibleRows") or 0),
                    "fromRetentionDays": int(l_item.get("retentionDays") or 0),
                    "toRetentionDays": int(r_item.get("retentionDays") or 0),
                    "fromStatus": l_item.get("status"),
                    "toStatus": r_item.get("status"),
                }
            )

        def hourly_attempts(payload: dict[str, Any]) -> int:
            hourly = payload.get("hourlyCapacity")
            if isinstance(hourly, dict):
                return int(hourly.get("totalAttempts") or 0)
            return 0

        return {
            "fromSnapshotId": from_id,
            "toSnapshotId": to_id,
            "fromGeneratedAt": left["generatedAt"],
            "toGeneratedAt": right["generatedAt"],
            "fromWindowDays": left["windowDays"],
            "toWindowDays": right["windowDays"],
            "datasetCountDelta": right["datasetCount"] - left["datasetCount"],
            "totalRowsDelta": right["totalRows"] - left["totalRows"],
            "eligibleRowsDelta": right["eligibleRows"] - left["eligibleRows"],
            "trafficAttemptsDelta": trend_sum(right_payload, "trafficAttempts")
            - trend_sum(left_payload, "trafficAttempts"),
            "trafficTokensDelta": trend_sum(right_payload, "trafficTokens")
            - trend_sum(left_payload, "trafficTokens"),
            "hourlyAttemptsDelta": hourly_attempts(right_payload) - hourly_attempts(left_payload),
            "datasets": datasets,
        }

    def visualize(self, snapshot_id: str) -> str:
        snapshot = self.get_snapshot(snapshot_id)
        payload = self.snapshot_payload(snapshot_id)
        report = payload.get("governanceReport") or {}
        rows = []
        for item in report.get("datasets") or []:
            rows.append(
                "<tr>"
                f"<td>{html.escape(str(item.get('dataset')))}</td>"
                f"<td>{html.escape(str(item.get('tableName')))}</td>"
                f"<td>{item.get('retentionDays')}</td>"
                f"<td>{item.get('totalRows')}</td>"
                f"<td>{item.get('eligibleRows')}</td>"
                f"<td>{html.escape(str(item.get('status')))}</td>"
                "</tr>"
            )
        comparison_rows = []
        for item in (payload.get("trendReport") or {}).get("comparisons") or []:
            comparison_rows.append(
                "<tr>"
                f"<td>{html.escape(str(item.get('metric')))}</td>"
                f"<td>{item.get('currentTotal')}</td>"
                f"<td>{item.get('previousTotal')}</td>"
                f"<td>{item.get('changeRate')}</td>"
                f"<td>{html.escape(str(item.get('direction')))}</td>"
                "</tr>"
            )
        title = f"Governance Snapshot {html.escape(snapshot_id)}"
        return (
            '<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">'
            f"<title>{title}</title>"
            "<style>body{font-family:sans-serif;margin:24px;color:#1f2933}"
            "table{border-collapse:collapse;margin:12px 0 24px;width:100%}"
            "th,td{border:1px solid #d9e2ec;padding:6px 10px;text-align:left;font-size:13px}"
            "th{background:#f0f4f8}code{background:#f0f4f8;padding:2px 6px}</style></head><body>"
            f"<h1>{title}</h1>"
            f"<p>生成时间：<code>{html.escape(str(snapshot['generatedAt']))}</code>，"
            f"触发类型：<code>{html.escape(str(snapshot['triggerType']))}</code>，"
            f"归档状态：<code>{html.escape(str(snapshot['archiveStatus']))}</code>，"
            f"payload SHA-256：<code>{html.escape(str(snapshot['payloadHash']))}</code>，"
            f"大小：{snapshot['payloadSizeBytes']} bytes</p>"
            "<h2>十类数据集</h2><table><thead><tr><th>dataset</th><th>table</th>"
            "<th>retentionDays</th><th>totalRows</th><th>eligibleRows</th><th>status</th>"
            f"</tr></thead><tbody>{''.join(rows)}</tbody></table>"
            "<h2>趋势对比</h2><table><thead><tr><th>metric</th><th>current</th>"
            "<th>previous</th><th>changeRate</th><th>direction</th></tr></thead>"
            f"<tbody>{''.join(comparison_rows)}</tbody></table>"
            "</body></html>"
        )

    # ---------------------------------------------------------- archive objects
    def _object_row(self, object_id: str) -> Any:
        with self.database.engine.connect() as conn:
            row = (
                conn.execute(
                    select(GOVERNANCE_ARCHIVE_OBJECTS).where(
                        GOVERNANCE_ARCHIVE_OBJECTS.c.id == object_id
                    )
                )
                .mappings()
                .first()
            )
        if row is None:
            raise ApiError.not_found("归档对象不存在")
        return row

    def _lifecycle_state(self, row: Any, now_ms: int) -> str:
        if int(row["lifecycle_retention_days"] or 0) <= 0 or row["lifecycle_expires_at"] is None:
            return "FOREVER"
        return "ACTIVE" if now_ms < int(row["lifecycle_expires_at"]) else "EXPIRED"

    def _object_response(self, row: Any) -> dict[str, Any]:
        state = self._lifecycle_state(row, utc_now_ms())
        return {
            "id": row["id"],
            "snapshotId": row["snapshot_id"],
            "target": row["target"],
            "location": row["location"],
            "objectKey": row["object_key"],
            "bucket": row["bucket"],
            "checksumSha256": row["checksum_sha256"],
            "sizeBytes": int(row["size_bytes"]),
            "verificationStatus": row["verification_status"],
            "verificationMethod": row["verification_method"],
            "lastVerifiedAt": self._iso(row["last_verified_at"]),
            "lastVerificationError": row["last_verification_error"],
            "verificationCount": int(row["verification_count"]),
            "restoreStatus": row["restore_status"],
            "lastRestoreVerifiedAt": self._iso(row["last_restore_verified_at"]),
            "restoreVerificationCount": int(row["restore_verification_count"]),
            "lifecyclePolicy": row["lifecycle_policy"],
            "lifecycleRetentionDays": int(row["lifecycle_retention_days"]),
            "lifecycleExpiresAt": self._iso(row["lifecycle_expires_at"]),
            "archivedAt": self._iso(row["archived_at"]),
            "createdAt": self._iso(row["created_at"]),
            "updatedAt": self._iso(row["updated_at"]),
            "lifecycleState": state,
        }

    def list_objects(
        self,
        target: str | None = None,
        verification_status: str | None = None,
        restore_status: str | None = None,
        lifecycle_state: str | None = None,
        snapshot_id: str | None = None,
        limit: int | None = None,
    ) -> list[dict[str, Any]]:
        size = MAX_LIST_SIZE if limit is None or limit <= 0 else min(MAX_LIST_SIZE, int(limit))
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(GOVERNANCE_ARCHIVE_OBJECTS).order_by(
                        GOVERNANCE_ARCHIVE_OBJECTS.c.archived_at.desc()
                    )
                )
                .mappings()
                .all()
            )
        now_ms = utc_now_ms()
        result: list[dict[str, Any]] = []
        for row in rows:
            if target and str(row["target"]).upper() != target.strip().upper():
                continue
            if verification_status and (
                str(row["verification_status"]).upper() != verification_status.strip().upper()
            ):
                continue
            if restore_status and (
                str(row["restore_status"]).upper() != restore_status.strip().upper()
            ):
                continue
            if snapshot_id and row["snapshot_id"] != snapshot_id:
                continue
            if lifecycle_state and (
                self._lifecycle_state(row, now_ms) != lifecycle_state.strip().upper()
            ):
                continue
            result.append(self._object_response(row))
            if len(result) >= size:
                break
        return result

    def get_object(self, object_id: str) -> dict[str, Any]:
        return self._object_response(self._object_row(object_id))

    def object_stats(self) -> dict[str, Any]:
        with self.database.engine.connect() as conn:
            rows = conn.execute(select(GOVERNANCE_ARCHIVE_OBJECTS)).mappings().all()
        now_ms = utc_now_ms()

        def counter(values: list[str]) -> dict[str, int]:
            counts: dict[str, int] = {}
            for value in values:
                key = (value or "UNKNOWN").strip().upper() or "UNKNOWN"
                counts[key] = counts.get(key, 0) + 1
            return counts

        states = [self._lifecycle_state(row, now_ms) for row in rows]
        failed = sum(
            1
            for row in rows
            if str(row["verification_status"]).upper()
            in (STATUS_MISSING, STATUS_CORRUPTED, STATUS_FAILED)
        )
        return {
            "generatedAt": self._iso(now_ms),
            "totalObjects": len(rows),
            "totalSizeBytes": int(sum(int(row["size_bytes"] or 0) for row in rows)),
            "byTarget": counter([str(row["target"]) for row in rows]),
            "byVerificationStatus": counter([str(row["verification_status"]) for row in rows]),
            "byRestoreStatus": counter([str(row["restore_status"]) for row in rows]),
            "byLifecycleState": counter(states),
            "failedVerificationObjects": failed,
            "dueLifecycleObjects": sum(1 for state in states if state == "EXPIRED"),
        }

    def lifecycle_policy(self) -> dict[str, Any]:
        mode = self._archive_mode() or "none"
        retention = max(0, int(self.settings.relay_governance_lifecycle_retention_days))
        prefix = self.settings.governance_s3_prefix.strip().strip("/")
        rule_id = (
            self.settings.relay_governance_s3_lifecycle_rule_id.strip()
            or "openrouter-relay-archive-lifecycle"
        )
        s3_lifecycle_enabled = mode == "s3" and retention > 0
        with self.database.engine.connect() as conn:
            rows = conn.execute(
                select(
                    GOVERNANCE_ARCHIVE_OBJECTS.c.lifecycle_retention_days,
                    GOVERNANCE_ARCHIVE_OBJECTS.c.lifecycle_expires_at,
                )
            ).all()
        now_ms = utc_now_ms()
        due = active = forever = 0
        for retention_days, expires_at in rows:
            if int(retention_days or 0) <= 0 or expires_at is None:
                forever += 1
            elif now_ms < int(expires_at):
                active += 1
            else:
                due += 1
        return {
            "generatedAt": self._iso(now_ms),
            "archiveMode": mode,
            "retentionDays": retention,
            "s3RuleId": rule_id,
            "s3Bucket": self.settings.governance_s3_bucket.strip() or None,
            "s3Prefix": prefix,
            "localDirectory": str(self._local_directory()),
            "s3LifecycleEnabled": s3_lifecycle_enabled,
            "dueObjects": due,
            "activeObjects": active,
            "foreverObjects": forever,
            "s3LifecycleRule": {
                "id": rule_id,
                "status": "Enabled" if s3_lifecycle_enabled else "Disabled",
                "filterPrefix": prefix,
                "expirationDays": retention if retention > 0 else None,
                "note": "Preview only; apply this rule in the object store outside the application",
            },
        }

    def _read_object(self, row: Any) -> bytes:
        target = str(row["target"]).upper()
        if target == "LOCAL":
            path = Path(str(row["location"]))
            if not path.is_file():
                raise _ArchiveObjectMissing("归档对象不存在")
            return path.read_bytes()
        if target == "S3":
            ok, error = self._s3_configured()
            if not ok:
                raise RuntimeError(error or "S3 未配置")
            if row["bucket"] and str(row["bucket"]) != self.settings.governance_s3_bucket.strip():
                raise RuntimeError("归档桶不在当前配置范围内")
            try:
                url, headers, _ = _signed_s3_request("GET", self.settings, str(row["object_key"]))
                with httpx.Client(timeout=10.0, trust_env=False) as client:
                    response = client.get(url, headers=headers)
            except Exception as exc:  # noqa: BLE001
                raise RuntimeError(str(exc) or type(exc).__name__) from exc
            if response.status_code == 404:
                raise _ArchiveObjectMissing("归档对象不存在")
            if response.status_code >= 300:
                raise RuntimeError(f"S3 读取失败: HTTP {response.status_code}")
            return response.content
        raise RuntimeError(f"不支持的归档目标: {row['target']}")

    @staticmethod
    def _restorable(data: bytes) -> bool:
        try:
            payload = json.loads(data.decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return False
        return isinstance(payload, dict) and isinstance(payload.get("governanceReport"), dict)

    def verify_object(self, object_id: str, restore: bool = False) -> dict[str, Any]:
        row = self._object_row(object_id)
        now_ms = utc_now_ms()
        previous_status = row["verification_status"]
        target = str(row["target"]).upper()
        method = "S3_SHA256" if target == "S3" else "LOCAL_SHA256"
        restore_status = row["restore_status"]
        restore_verified = False
        actual_checksum = None
        actual_size = 0
        size_matches = False
        checksum_matches = False
        error: str | None = None
        try:
            data = self._read_object(row)
            actual_size = len(data)
            actual_checksum = _sha256_hex(data)
            size_matches = actual_size == int(row["size_bytes"])
            checksum_matches = actual_checksum.lower() == str(row["checksum_sha256"]).lower()
            if size_matches and checksum_matches:
                status = STATUS_VERIFIED
                if restore:
                    if self._restorable(data):
                        restore_status = STATUS_VERIFIED
                        restore_verified = True
                    else:
                        restore_status = STATUS_FAILED
                        error = "归档对象校验通过但无法解析为治理快照"
            else:
                status = STATUS_CORRUPTED
                mismatches = []
                if not size_matches:
                    mismatches.append("size_mismatch")
                if not checksum_matches:
                    mismatches.append("checksum_mismatch")
                error = ",".join(mismatches)
                if restore:
                    restore_status = STATUS_FAILED
        except _ArchiveObjectMissing as exc:
            status = STATUS_MISSING
            error = str(exc)
            if restore:
                restore_status = STATUS_FAILED
        except Exception as exc:  # noqa: BLE001
            status = STATUS_FAILED
            error = str(exc) or type(exc).__name__
            if restore:
                restore_status = STATUS_FAILED
        values: dict[str, Any] = {
            "verification_status": status,
            "verification_method": method,
            "last_verified_at": now_ms,
            "verification_count": int(row["verification_count"] or 0) + 1,
            "last_verification_error": _truncate(error),
            "updated_at": now_ms,
        }
        if restore:
            values["restore_status"] = restore_status or STATUS_FAILED
            values["restore_verification_count"] = int(row["restore_verification_count"] or 0) + 1
            if restore_verified:
                values["last_restore_verified_at"] = now_ms
        with self.database.engine.begin() as conn:
            conn.execute(
                update(GOVERNANCE_ARCHIVE_OBJECTS)
                .where(GOVERNANCE_ARCHIVE_OBJECTS.c.id == object_id)
                .values(**values)
            )
        return {
            "objectId": object_id,
            "snapshotId": row["snapshot_id"],
            "target": target,
            "status": status,
            "previousStatus": previous_status,
            "expectedChecksumSha256": row["checksum_sha256"],
            "actualChecksumSha256": actual_checksum,
            "expectedSizeBytes": int(row["size_bytes"]),
            "actualSizeBytes": actual_size,
            "checksumMatches": checksum_matches,
            "sizeMatches": size_matches,
            "restoreRequested": restore,
            "restoreVerified": restore_verified,
            "restoreStatus": values.get("restore_status", row["restore_status"]),
            "error": _truncate(error),
            "verifiedAt": self._iso(now_ms),
        }

    def verify_batch(
        self, limit: int | None = None, restore: bool | None = None
    ) -> list[dict[str, Any]]:
        configured = max(1, int(self.settings.relay_governance_verification_batch_size))
        size = configured if limit is None or limit <= 0 else min(MAX_LIST_SIZE, max(1, int(limit)))
        restore_requested = (
            bool(self.settings.relay_governance_restore_verification_enabled)
            if restore is None
            else bool(restore)
        )
        with self.database.engine.connect() as conn:
            unverified = [
                row[0]
                for row in conn.execute(
                    select(GOVERNANCE_ARCHIVE_OBJECTS.c.id)
                    .where(GOVERNANCE_ARCHIVE_OBJECTS.c.verification_status == STATUS_UNVERIFIED)
                    .order_by(GOVERNANCE_ARCHIVE_OBJECTS.c.archived_at.asc())
                ).all()
            ]
            ordered = [
                row[0]
                for row in conn.execute(
                    select(GOVERNANCE_ARCHIVE_OBJECTS.c.id).order_by(
                        GOVERNANCE_ARCHIVE_OBJECTS.c.last_verified_at.asc(),
                        GOVERNANCE_ARCHIVE_OBJECTS.c.archived_at.asc(),
                    )
                ).all()
            ]
        ids: list[str] = []
        for object_id in unverified + [item for item in ordered if item not in unverified]:
            if object_id not in ids:
                ids.append(object_id)
            if len(ids) >= size:
                break
        return [self.verify_object(object_id, restore=restore_requested) for object_id in ids]

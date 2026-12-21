from __future__ import annotations

import json
import logging
import re
import threading
from datetime import datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import select, update
from sqlalchemy.exc import IntegrityError

from .config import Settings
from .db import OPERATIONAL_EVENTS, OPERATIONAL_METRICS_DAILY, Database, utc_now_ms
from .errors import ApiError

logger = logging.getLogger(__name__)

SAFE_EVENT = re.compile(r"[a-z0-9._-]+")
ALLOWED_STATUSES = {"success", "degraded", "warning", "failed"}
MAX_DETAILS_BYTES = 16_384
METRIC_COLUMNS = (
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
)


class OperationsService:
    """运维事件 + 运营日指标（对应旧 OperationalEventService / OperationalMetricsService）。

    运营日指标先在进程内累加，由后台循环（或测试/摘要查询）批量落库，避免每个计数事件
    都产生一次 SQLite 同步写。
    """

    def __init__(self, database: Database, settings: Settings) -> None:
        self.database = database
        self.settings = settings
        self._lock = threading.Lock()
        self._pending: dict[str, dict[str, int]] = {}

    # ------------------------------------------------------------------ helpers
    def _tz(self) -> ZoneInfo:
        return ZoneInfo(self.settings.business_timezone)

    def _iso(self, epoch_ms: int | None) -> str | None:
        if epoch_ms is None:
            return None
        value = datetime.fromtimestamp(epoch_ms / 1000, tz=self._tz()).replace(tzinfo=None)
        return value.isoformat(timespec="seconds")

    @staticmethod
    def _token(raw: Any, field: str, max_length: int = 32) -> str:
        if not isinstance(raw, str) or not raw.strip():
            raise ApiError.bad_request(f"{field} 不能为空")
        normalized = raw.strip().lower()
        if len(normalized) > max_length or not SAFE_EVENT.fullmatch(normalized):
            raise ApiError.bad_request(f"{field} 格式不合法")
        return normalized

    def _parse_occurred_at(self, raw: Any, now: datetime) -> datetime:
        if raw is None or (isinstance(raw, str) and not raw.strip()):
            return now
        if not isinstance(raw, str):
            raise ApiError.bad_request("occurredAt 需为 ISO 时间字符串")
        text = raw.strip()
        try:
            parsed = datetime.fromisoformat(text.replace("Z", "+00:00"))
        except ValueError as exc:
            raise ApiError.bad_request("occurredAt 需为 ISO 时间字符串") from exc
        tz = self._tz()
        if parsed.tzinfo is None:
            return parsed.replace(tzinfo=tz)
        return parsed.astimezone(tz)

    # ------------------------------------------------------------- operational events
    def record_event(self, body: Any) -> dict[str, Any]:
        if not isinstance(body, dict) or not body:
            raise ApiError.bad_request("运维事件不能为空")
        event_type = self._token(body.get("eventType"), "eventType")
        status = self._token(body.get("status"), "status")
        if status not in ALLOWED_STATUSES:
            raise ApiError.bad_request("status 仅支持 success/degraded/warning/failed")
        raw_source = body.get("source")
        source: str | None = None
        if raw_source is not None and str(raw_source).strip():
            source = str(raw_source).strip()[:128]
        tz = self._tz()
        now = datetime.now(tz)
        occurred = self._parse_occurred_at(body.get("occurredAt"), now)
        if occurred > now + timedelta(minutes=5):
            raise ApiError.bad_request("occurredAt 不能显著晚于当前时间")
        details = body.get("details")
        if details is None or details == {}:
            details_json = "{}"
        elif not isinstance(details, dict):
            raise ApiError.bad_request("details 必须是对象")
        else:
            try:
                details_json = json.dumps(details, ensure_ascii=False, separators=(",", ":"))
            except (TypeError, ValueError) as exc:
                raise ApiError.bad_request("details 无法序列化") from exc
            if len(details_json.encode("utf-8")) > MAX_DETAILS_BYTES:
                raise ApiError.bad_request("details 超过 16384 字节限制")
        occurred_ms = int(occurred.timestamp() * 1000)
        recorded_ms = utc_now_ms()
        with self.database.engine.begin() as conn:
            result = conn.execute(
                OPERATIONAL_EVENTS.insert().values(
                    event_type=event_type,
                    status=status,
                    source=source,
                    details_json=details_json,
                    occurred_at=occurred_ms,
                    recorded_at=recorded_ms,
                )
            )
            event_id = int(result.inserted_primary_key[0])
        return {
            "id": event_id,
            "eventType": event_type,
            "status": status,
            "source": source,
            "detailsJson": details_json,
            "occurredAt": self._iso(occurred_ms),
            "recordedAt": self._iso(recorded_ms),
        }

    def event_summary(self, days: int = 7) -> dict[str, Any]:
        window_days = 7 if days is None or days <= 0 else min(90, max(1, days))
        now = datetime.now(self._tz())
        cutoff_ms = int((now - timedelta(days=window_days - 1)).timestamp() * 1000)
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(OPERATIONAL_EVENTS)
                    .where(OPERATIONAL_EVENTS.c.occurred_at >= cutoff_ms)
                    .order_by(OPERATIONAL_EVENTS.c.occurred_at.desc())
                )
                .mappings()
                .all()
            )
        successes = degraded = failed = 0
        by_type: dict[str, int] = {}
        by_status: dict[str, int] = {}
        type_counts: dict[str, list[int]] = {}
        oldest = newest = None
        for row in rows:
            event_type = str(row["event_type"])
            status = str(row["status"])
            by_type[event_type] = by_type.get(event_type, 0) + 1
            by_status[status] = by_status.get(status, 0) + 1
            counts = type_counts.setdefault(event_type, [0, 0, 0, 0])
            counts[0] += 1
            if status == "success":
                successes += 1
                counts[1] += 1
            elif status in ("degraded", "warning"):
                degraded += 1
                counts[2] += 1
            elif status == "failed":
                failed += 1
                counts[3] += 1
            occurred_at = int(row["occurred_at"])
            if oldest is None or occurred_at < oldest:
                oldest = occurred_at
            if newest is None or occurred_at > newest:
                newest = occurred_at
        type_summaries = [
            {
                "eventType": event_type,
                "total": counts[0],
                "successes": counts[1],
                "degraded": counts[2],
                "failed": counts[3],
                "failureRate": (counts[3] / counts[0]) if counts[0] else 0.0,
            }
            for event_type, counts in type_counts.items()
        ]
        type_summaries.sort(key=lambda item: (-item["total"], item["eventType"]))
        return {
            "windowDays": window_days,
            "total": len(rows),
            "successes": successes,
            "degraded": degraded,
            "failed": failed,
            "byType": by_type,
            "byStatus": by_status,
            "typeSummaries": type_summaries,
            "oldestOccurredAt": self._iso(oldest),
            "newestOccurredAt": self._iso(newest),
        }

    # ----------------------------------------------------------- operational metrics
    def increment(self, metric: str, amount: int = 1) -> None:
        if metric not in METRIC_COLUMNS or amount <= 0:
            return
        day = datetime.now(self._tz()).date().isoformat()
        with self._lock:
            bucket = self._pending.setdefault(day, {})
            bucket[metric] = bucket.get(metric, 0) + amount

    def flush(self) -> bool:
        with self._lock:
            if not self._pending:
                return True
            pending = self._pending
            self._pending = {}
        ok = True
        for day in sorted(pending):
            deltas = {key: value for key, value in pending[day].items() if value > 0}
            if not deltas:
                continue
            try:
                self._apply_daily(day, deltas)
            except Exception:  # noqa: BLE001
                ok = False
                logger.warning("operational metrics flush failed for %s", day, exc_info=True)
                with self._lock:
                    bucket = self._pending.setdefault(day, {})
                    for key, value in deltas.items():
                        bucket[key] = bucket.get(key, 0) + value
        return ok

    def _apply_daily(self, day: str, deltas: dict[str, int]) -> None:
        now_ms = utc_now_ms()
        table = OPERATIONAL_METRICS_DAILY
        with self.database.engine.begin() as conn:
            touched = conn.execute(
                update(table).where(table.c.date == day).values(last_updated_at=now_ms)
            ).rowcount
            if not touched:
                try:
                    with conn.begin_nested():
                        conn.execute(
                            table.insert().values(
                                id=day,
                                date=day,
                                last_updated_at=now_ms,
                            )
                        )
                except IntegrityError:
                    pass
            values: dict[str, Any] = {"last_updated_at": now_ms}
            for column_name, delta in deltas.items():
                values[column_name] = table.c[column_name] + delta
            conn.execute(update(table).where(table.c.date == day).values(**values))

    def metrics_summary(self, days: int = 7) -> dict[str, Any]:
        window_days = 7 if days is None or days <= 0 else min(90, max(1, days))
        self.flush()
        today = datetime.now(self._tz()).date()
        from_day = (today - timedelta(days=window_days - 1)).isoformat()
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(OPERATIONAL_METRICS_DAILY).where(
                        OPERATIONAL_METRICS_DAILY.c.date >= from_day
                    )
                )
                .mappings()
                .all()
            )
        totals = {
            column: int(sum(int(row[column] or 0) for row in rows))
            for column in METRIC_COLUMNS
        }

        def rate(numerator: int, denominator: int) -> float:
            return (numerator / denominator) if denominator else 0.0

        return {
            "windowDays": window_days,
            "entryRequests": totals["entry_requests"],
            "rateLimited": totals["rate_limited"],
            "queueRejected": totals["queue_rejected"],
            "chatRequests": totals["chat_requests"],
            "chatFailures": totals["chat_failures"],
            "upstreamAttempts": totals["upstream_attempts"],
            "upstreamFailures": totals["upstream_failures"],
            "switches": totals["switches"],
            "cooldowns": totals["cooldowns"],
            "backoffs": totals["backoffs"],
            "entryRateLimitRate": rate(totals["rate_limited"], totals["entry_requests"]),
            "queueRejectionRate": rate(
                totals["queue_rejected"],
                totals["upstream_attempts"] + totals["queue_rejected"],
            ),
            "chatFailureRate": rate(totals["chat_failures"], totals["chat_requests"]),
            "upstreamErrorRate": rate(totals["upstream_failures"], totals["upstream_attempts"]),
            "upstream429Rate": rate(totals["cooldowns"], totals["upstream_attempts"]),
            "switchRate": rate(totals["switches"], totals["chat_requests"]),
        }

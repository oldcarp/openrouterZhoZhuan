from __future__ import annotations

import hashlib
import threading
import time
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import case, select, update
from sqlalchemy.exc import IntegrityError

from .config import Settings
from .db import (
    MODEL_TRAFFIC_BREAKDOWN_DAILY,
    MODEL_TRAFFIC_DAILY,
    MODEL_TRAFFIC_HOURLY,
    Database,
    utc_now_ms,
)

LATENCY_BUCKET_COLUMNS = (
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
)
LATENCY_BUCKET_BOUNDS = (100, 250, 500, 1_000, 2_000, 5_000, 10_000, 30_000, 60_000)


def _hash(*parts: Any) -> str:
    source = "\x00".join(str(part) for part in parts)
    return hashlib.sha256(source.encode("utf-8")).hexdigest()


@dataclass(frozen=True)
class ModelTrafficProfile:
    attempts: int = 0
    successes: int = 0
    failures: int = 0
    rate_limited: int = 0
    region_blocked: int = 0
    timeouts: int = 0
    total_latency_millis: int = 0
    max_latency_millis: int = 0

    @property
    def success_rate(self) -> float:
        return 0.0 if self.attempts == 0 else self.successes / self.attempts

    @property
    def failure_rate(self) -> float:
        return 0.0 if self.attempts == 0 else self.failures / self.attempts

    @property
    def rate_limited_rate(self) -> float:
        return 0.0 if self.attempts == 0 else self.rate_limited / self.attempts

    @property
    def region_blocked_rate(self) -> float:
        return 0.0 if self.attempts == 0 else self.region_blocked / self.attempts

    @property
    def timeout_rate(self) -> float:
        return 0.0 if self.attempts == 0 else self.timeouts / self.attempts

    @property
    def average_latency_millis(self) -> float:
        return 0.0 if self.attempts == 0 else self.total_latency_millis / self.attempts

    def plus(self, other: ModelTrafficProfile | None) -> ModelTrafficProfile:
        if other is None:
            return self
        return ModelTrafficProfile(
            attempts=self.attempts + other.attempts,
            successes=self.successes + other.successes,
            failures=self.failures + other.failures,
            rate_limited=self.rate_limited + other.rate_limited,
            region_blocked=self.region_blocked + other.region_blocked,
            timeouts=self.timeouts + other.timeouts,
            total_latency_millis=self.total_latency_millis + other.total_latency_millis,
            max_latency_millis=max(self.max_latency_millis, other.max_latency_millis),
        )


EMPTY_PROFILE = ModelTrafficProfile()


@dataclass(frozen=True)
class DailyTrafficPoint:
    day: date
    attempts: int
    successes: int
    failures: int
    rate_limited: int
    region_blocked: int
    timeouts: int
    total_latency_millis: int


@dataclass(frozen=True)
class HourlyTrafficPoint:
    hour_start: datetime
    attempts: int
    successes: int
    failures: int
    rate_limited: int
    region_blocked: int
    timeouts: int
    total_latency_millis: int
    max_latency_millis: int
    prompt_tokens: int
    completion_tokens: int
    total_tokens: int
    usage_samples: int
    total_cost_usd: float
    histogram: tuple[int, ...]

    def plus(self, other: HourlyTrafficPoint | None) -> HourlyTrafficPoint:
        if other is None:
            return self
        return HourlyTrafficPoint(
            hour_start=self.hour_start,
            attempts=self.attempts + other.attempts,
            successes=self.successes + other.successes,
            failures=self.failures + other.failures,
            rate_limited=self.rate_limited + other.rate_limited,
            region_blocked=self.region_blocked + other.region_blocked,
            timeouts=self.timeouts + other.timeouts,
            total_latency_millis=self.total_latency_millis + other.total_latency_millis,
            max_latency_millis=max(self.max_latency_millis, other.max_latency_millis),
            prompt_tokens=self.prompt_tokens + other.prompt_tokens,
            completion_tokens=self.completion_tokens + other.completion_tokens,
            total_tokens=self.total_tokens + other.total_tokens,
            usage_samples=self.usage_samples + other.usage_samples,
            total_cost_usd=self.total_cost_usd + other.total_cost_usd,
            histogram=tuple(
                a + b for a, b in zip(self.histogram, other.histogram, strict=False)
            ),
        )


def latency_bucket_index(latency_millis: int) -> int:
    safe = max(0, int(latency_millis))
    for index, bound in enumerate(LATENCY_BUCKET_BOUNDS):
        if safe <= bound:
            return index
    return len(LATENCY_BUCKET_BOUNDS)


def histogram_percentile(
    histogram: tuple[int, ...] | list[int], percentile: float, fallback_max_latency_millis: int
) -> int:
    values = list(histogram) + [0] * (10 - len(histogram))
    total = sum(values[:10])
    if total <= 0:
        return 0
    clamped = max(0.01, min(100.0, float(percentile)))
    rank = max(1, int(-(-(clamped / 100.0 * total) // 1)))
    bounds = list(LATENCY_BUCKET_BOUNDS) + [max(60_001, int(fallback_max_latency_millis))]
    cumulative = 0
    for index in range(10):
        cumulative += values[index]
        if cumulative >= rank:
            return bounds[index]
    return max(60_000, int(fallback_max_latency_millis))


def normalize_pool(value: Any) -> str:
    if value is None or not str(value).strip():
        return "unknown"
    return str(value).strip().lower()[:32]


def normalize_request_type(value: Any) -> str:
    if value is None or not str(value).strip():
        return "STANDARD"
    return str(value).strip().upper()[:32]


def estimated_cost_usd(
    model: dict[str, Any] | None, prompt_tokens: int, completion_tokens: int
) -> float:
    if not model:
        return 0.0

    def safe(value: Any) -> float:
        try:
            number = float(value or 0.0)
        except (TypeError, ValueError):
            return 0.0
        if number != number or number in (float("inf"), float("-inf")) or number < 0.0:
            return 0.0
        return number

    cost = max(0, int(prompt_tokens)) * safe(model.get("input_cost")) + max(
        0, int(completion_tokens)
    ) * safe(model.get("output_cost"))
    if cost != cost or cost in (float("inf"), float("-inf")):
        return 0.0
    return max(0.0, cost)


class TrafficService:
    """流量画像记录与查询（对应旧 ModelTrafficStatsService）。"""

    def __init__(self, database: Database, settings: Settings) -> None:
        self.database = database
        self.settings = settings
        self._lock = threading.Lock()
        self._cache: dict[str, tuple[float, Any]] = {}

    # ------------------------------------------------------------------ helpers
    def _tz(self) -> ZoneInfo:
        return ZoneInfo(self.settings.business_timezone)

    def now_local(self) -> datetime:
        return datetime.now(self._tz()).replace(tzinfo=None)

    def today_local(self) -> date:
        return self.now_local().date()

    def _local_to_ms(self, value: datetime) -> int:
        aware = value.replace(tzinfo=self._tz()) if value.tzinfo is None else value
        return int(aware.timestamp() * 1000)

    def _ms_to_local(self, value: int) -> datetime:
        return datetime.fromtimestamp(int(value) / 1000, tz=self._tz()).replace(tzinfo=None)

    def _invalidate(self) -> None:
        with self._lock:
            self._cache.clear()

    def _cached(self, key: str, loader: Any) -> Any:
        ttl = int(self.settings.relay_traffic_cache_seconds)
        if ttl <= 0:
            return loader()
        now = time.monotonic()
        with self._lock:
            entry = self._cache.get(key)
            if entry is not None and entry[0] > now:
                return entry[1]
        loaded = loader()
        with self._lock:
            self._cache[key] = (now + ttl, loaded)
        return loaded

    def _normalize_days(self, requested_days: int | None) -> int:
        days = (
            int(self.settings.relay_traffic_window_days)
            if not requested_days or requested_days <= 0
            else int(requested_days)
        )
        return max(1, min(90, days))

    # ---------------------------------------------------------------- recording
    def record_attempt(
        self,
        model_id: str,
        success: bool,
        latency_millis: int,
        error_code: str | None = None,
        upstream_status: int | None = None,
        pool: str | None = None,
        request_type: str | None = None,
        prompt_tokens: int = 0,
        completion_tokens: int = 0,
        total_tokens: int = 0,
        cost_usd: float = 0.0,
        with_usage: bool = False,
    ) -> None:
        if not model_id or not str(model_id).strip():
            return
        safe_latency = max(0, int(latency_millis or 0))
        safe_prompt = max(0, int(prompt_tokens or 0))
        safe_completion = max(0, int(completion_tokens or 0))
        safe_total = int(total_tokens or 0)
        if safe_total <= 0:
            safe_total = safe_prompt + safe_completion
        has_usage = bool(with_usage) and (safe_prompt > 0 or safe_completion > 0 or safe_total > 0)
        usage_samples = 1 if has_usage else 0
        try:
            safe_cost = float(cost_usd or 0.0)
        except (TypeError, ValueError):
            safe_cost = 0.0
        if safe_cost != safe_cost or safe_cost in (float("inf"), float("-inf")):
            safe_cost = 0.0
        safe_cost = max(0.0, safe_cost) if has_usage else 0.0
        normalized_pool = normalize_pool(pool)
        normalized_type = normalize_request_type(request_type)
        status = int(upstream_status) if upstream_status is not None else None
        code = str(error_code or "").strip().lower()
        rate_limited = status == 429 or code == "rate_limited"
        region_blocked = status == 403 and code == "region_blocked"
        timeout = status in (408, 504) or code == "timeout"
        now = self.now_local()
        day_text = now.date().isoformat()
        hour_local = now.replace(minute=0, second=0, microsecond=0)
        hour_ms = self._local_to_ms(hour_local)
        now_ms = utc_now_ms()
        changed = False
        try:
            with self.database.engine.begin() as conn:
                self._update_aggregate(
                    conn,
                    model_id,
                    day_text,
                    success,
                    safe_latency,
                    rate_limited,
                    region_blocked,
                    timeout,
                    now_ms,
                )
            changed = True
        except Exception:
            pass
        try:
            with self.database.engine.begin() as conn:
                self._update_breakdown(
                    conn,
                    model_id,
                    normalized_pool,
                    normalized_type,
                    day_text,
                    success,
                    safe_latency,
                    rate_limited,
                    region_blocked,
                    timeout,
                    now_ms,
                )
            changed = True
        except Exception:
            pass
        try:
            with self.database.engine.begin() as conn:
                self._update_hourly(
                    conn,
                    model_id,
                    normalized_pool,
                    normalized_type,
                    hour_local,
                    hour_ms,
                    success,
                    safe_latency,
                    rate_limited,
                    region_blocked,
                    timeout,
                    safe_prompt,
                    safe_completion,
                    safe_total,
                    usage_samples,
                    safe_cost,
                    now_ms,
                )
            changed = True
        except Exception:
            pass
        if changed:
            self._invalidate()

    def record_usage(
        self,
        model_id: str,
        pool: str | None,
        request_type: str | None,
        prompt_tokens: int,
        completion_tokens: int,
        total_tokens: int,
        cost_usd: float,
        hour_start: datetime | None = None,
    ) -> None:
        if not model_id or not str(model_id).strip():
            return
        safe_prompt = max(0, int(prompt_tokens or 0))
        safe_completion = max(0, int(completion_tokens or 0))
        safe_total = int(total_tokens or 0)
        if safe_total <= 0:
            safe_total = safe_prompt + safe_completion
        if safe_prompt <= 0 and safe_completion <= 0 and safe_total <= 0:
            return
        try:
            safe_cost = float(cost_usd or 0.0)
        except (TypeError, ValueError):
            safe_cost = 0.0
        if safe_cost != safe_cost or safe_cost in (float("inf"), float("-inf")):
            safe_cost = 0.0
        safe_cost = max(0.0, safe_cost)
        hour_local = (hour_start or self.now_local()).replace(minute=0, second=0, microsecond=0)
        hour_ms = self._local_to_ms(hour_local)
        now_ms = utc_now_ms()
        try:
            with self.database.engine.begin() as conn:
                self._update_hourly_usage(
                    conn,
                    model_id,
                    normalize_pool(pool),
                    normalize_request_type(request_type),
                    hour_local,
                    hour_ms,
                    safe_prompt,
                    safe_completion,
                    safe_total,
                    safe_cost,
                    now_ms,
                )
            self._invalidate()
        except Exception:
            pass

    def _update_aggregate(
        self,
        conn: Any,
        model_id: str,
        day: str,
        success: bool,
        latency: int,
        rate_limited: bool,
        region_blocked: bool,
        timeout: bool,
        now_ms: int,
    ) -> None:
        def increment() -> int:
            table = MODEL_TRAFFIC_DAILY
            result = conn.execute(
                update(table)
                .where(table.c.model_id == model_id, table.c.date == day)
                .values(
                    attempts=table.c.attempts + 1,
                    successes=table.c.successes + (1 if success else 0),
                    failures=table.c.failures + (0 if success else 1),
                    rate_limited=table.c.rate_limited + (1 if rate_limited else 0),
                    region_blocked=table.c.region_blocked + (1 if region_blocked else 0),
                    timeouts=table.c.timeouts + (1 if timeout else 0),
                    total_latency_millis=table.c.total_latency_millis + latency,
                    max_latency_millis=case(
                        (table.c.max_latency_millis < latency, latency),
                        else_=table.c.max_latency_millis,
                    ),
                    last_updated_at=now_ms,
                )
            )
            return int(result.rowcount or 0)

        if increment() == 0:
            try:
                with conn.begin_nested():
                    conn.execute(
                        MODEL_TRAFFIC_DAILY.insert().values(
                            id=_hash(day, model_id),
                            model_id=model_id,
                            date=day,
                            attempts=0,
                            successes=0,
                            failures=0,
                            rate_limited=0,
                            region_blocked=0,
                            timeouts=0,
                            total_latency_millis=0,
                            max_latency_millis=0,
                            last_updated_at=now_ms,
                        )
                    )
            except IntegrityError:
                pass
            increment()

    def _update_breakdown(
        self,
        conn: Any,
        model_id: str,
        pool: str,
        request_type: str,
        day: str,
        success: bool,
        latency: int,
        rate_limited: bool,
        region_blocked: bool,
        timeout: bool,
        now_ms: int,
    ) -> None:
        table = MODEL_TRAFFIC_BREAKDOWN_DAILY
        where = (
            table.c.model_id == model_id,
            table.c.pool == pool,
            table.c.request_type == request_type,
            table.c.date == day,
        )

        def increment() -> int:
            result = conn.execute(
                update(table)
                .where(*where)
                .values(
                    attempts=table.c.attempts + 1,
                    successes=table.c.successes + (1 if success else 0),
                    failures=table.c.failures + (0 if success else 1),
                    rate_limited=table.c.rate_limited + (1 if rate_limited else 0),
                    region_blocked=table.c.region_blocked + (1 if region_blocked else 0),
                    timeouts=table.c.timeouts + (1 if timeout else 0),
                    total_latency_millis=table.c.total_latency_millis + latency,
                    max_latency_millis=case(
                        (table.c.max_latency_millis < latency, latency),
                        else_=table.c.max_latency_millis,
                    ),
                    last_updated_at=now_ms,
                )
            )
            return int(result.rowcount or 0)

        if increment() == 0:
            try:
                with conn.begin_nested():
                    conn.execute(
                        table.insert().values(
                            id=_hash(day, model_id, pool, request_type),
                            model_id=model_id,
                            pool=pool,
                            request_type=request_type,
                            date=day,
                            attempts=0,
                            successes=0,
                            failures=0,
                            rate_limited=0,
                            region_blocked=0,
                            timeouts=0,
                            total_latency_millis=0,
                            max_latency_millis=0,
                            last_updated_at=now_ms,
                        )
                    )
            except IntegrityError:
                pass
            increment()

    def _update_hourly(
        self,
        conn: Any,
        model_id: str,
        pool: str,
        request_type: str,
        hour_local: datetime,
        hour_ms: int,
        success: bool,
        latency: int,
        rate_limited: bool,
        region_blocked: bool,
        timeout: bool,
        prompt_tokens: int,
        completion_tokens: int,
        total_tokens: int,
        usage_samples: int,
        cost_usd: float,
        now_ms: int,
    ) -> None:
        table = MODEL_TRAFFIC_HOURLY
        where = (
            table.c.model_id == model_id,
            table.c.pool == pool,
            table.c.request_type == request_type,
            table.c.hour_start == hour_ms,
        )
        bucket_column = LATENCY_BUCKET_COLUMNS[latency_bucket_index(latency)]
        bucket_expr = getattr(table.c, bucket_column)

        def increment() -> int:
            values: dict[str, Any] = {
                "attempts": table.c.attempts + 1,
                "successes": table.c.successes + (1 if success else 0),
                "failures": table.c.failures + (0 if success else 1),
                "rate_limited": table.c.rate_limited + (1 if rate_limited else 0),
                "region_blocked": table.c.region_blocked + (1 if region_blocked else 0),
                "timeouts": table.c.timeouts + (1 if timeout else 0),
                "total_latency_millis": table.c.total_latency_millis + latency,
                "max_latency_millis": case(
                    (table.c.max_latency_millis < latency, latency),
                    else_=table.c.max_latency_millis,
                ),
                "prompt_tokens": table.c.prompt_tokens + prompt_tokens,
                "completion_tokens": table.c.completion_tokens + completion_tokens,
                "total_tokens": table.c.total_tokens + total_tokens,
                "usage_samples": table.c.usage_samples + usage_samples,
                "total_cost_usd": table.c.total_cost_usd + cost_usd,
                bucket_column: bucket_expr + 1,
                "last_updated_at": now_ms,
            }
            result = conn.execute(update(table).where(*where).values(**values))
            return int(result.rowcount or 0)

        if increment() == 0:
            try:
                with conn.begin_nested():
                    conn.execute(
                        table.insert().values(
                            id=_hash(hour_local.isoformat(), model_id, pool, request_type),
                            model_id=model_id,
                            pool=pool,
                            request_type=request_type,
                            hour_start=hour_ms,
                            attempts=0,
                            successes=0,
                            failures=0,
                            rate_limited=0,
                            region_blocked=0,
                            timeouts=0,
                            total_latency_millis=0,
                            max_latency_millis=0,
                            prompt_tokens=0,
                            completion_tokens=0,
                            total_tokens=0,
                            usage_samples=0,
                            total_cost_usd=0.0,
                            **{column: 0 for column in LATENCY_BUCKET_COLUMNS},
                            last_updated_at=now_ms,
                        )
                    )
            except IntegrityError:
                pass
            increment()

    def _update_hourly_usage(
        self,
        conn: Any,
        model_id: str,
        pool: str,
        request_type: str,
        hour_local: datetime,
        hour_ms: int,
        prompt_tokens: int,
        completion_tokens: int,
        total_tokens: int,
        cost_usd: float,
        now_ms: int,
    ) -> None:
        table = MODEL_TRAFFIC_HOURLY
        where = (
            table.c.model_id == model_id,
            table.c.pool == pool,
            table.c.request_type == request_type,
            table.c.hour_start == hour_ms,
        )

        def increment() -> int:
            result = conn.execute(
                update(table)
                .where(*where)
                .values(
                    prompt_tokens=table.c.prompt_tokens + prompt_tokens,
                    completion_tokens=table.c.completion_tokens + completion_tokens,
                    total_tokens=table.c.total_tokens + total_tokens,
                    usage_samples=table.c.usage_samples + 1,
                    total_cost_usd=table.c.total_cost_usd + cost_usd,
                    last_updated_at=now_ms,
                )
            )
            return int(result.rowcount or 0)

        if increment() == 0:
            try:
                with conn.begin_nested():
                    conn.execute(
                        table.insert().values(
                            id=_hash(hour_local.isoformat(), model_id, pool, request_type),
                            model_id=model_id,
                            pool=pool,
                            request_type=request_type,
                            hour_start=hour_ms,
                            attempts=0,
                            successes=0,
                            failures=0,
                            rate_limited=0,
                            region_blocked=0,
                            timeouts=0,
                            total_latency_millis=0,
                            max_latency_millis=0,
                            prompt_tokens=0,
                            completion_tokens=0,
                            total_tokens=0,
                            usage_samples=0,
                            total_cost_usd=0.0,
                            **{column: 0 for column in LATENCY_BUCKET_COLUMNS},
                            last_updated_at=now_ms,
                        )
                    )
            except IntegrityError:
                pass
            increment()

    # ------------------------------------------------------------------ queries
    def score(self, profile: ModelTrafficProfile | None) -> float:
        if profile is None or profile.attempts == 0:
            return 0.5
        min_samples = max(1, int(self.settings.relay_traffic_min_samples))
        latency_target = max(1.0, float(self.settings.relay_traffic_latency_target_millis))
        confidence = min(1.0, profile.attempts / min_samples)
        latency_penalty = min(1.0, profile.average_latency_millis / latency_target)
        empirical = max(
            0.0,
            min(
                1.0,
                profile.failure_rate * 0.45
                + profile.rate_limited_rate * 0.25
                + profile.region_blocked_rate * 0.15
                + profile.timeout_rate * 0.15
                + latency_penalty * 0.20,
            ),
        )
        return 0.5 * (1.0 - confidence) + empirical * confidence

    def profile(self, model_id: str) -> ModelTrafficProfile:
        if not model_id or not str(model_id).strip():
            return EMPTY_PROFILE
        return self.profiles(int(self.settings.relay_traffic_window_days)).get(
            model_id, EMPTY_PROFILE
        )

    def traffic_score(self, model_id: str) -> float:
        try:
            return self.score(self.profile(model_id))
        except Exception:
            return 0.5

    def traffic_score_for(
        self, model_id: str, pool: str | None = None, request_type: str | None = None
    ) -> float:
        try:
            global_profile = self.profile(model_id)
            global_score = self.score(global_profile)
            if not pool or not str(pool).strip():
                return global_score
            days = int(self.settings.relay_traffic_window_days)
            specific = self.breakdown_profiles(days, pool, request_type or "STANDARD").get(
                model_id, EMPTY_PROFILE
            )
            if specific.attempts == 0:
                return global_score
            min_samples = max(1, int(self.settings.relay_traffic_min_samples))
            weight = min(1.0, specific.attempts / min_samples)
            return self.score(specific) * weight + global_score * (1.0 - weight)
        except Exception:
            return 0.5

    def profiles(self, requested_days: int | None = None) -> dict[str, ModelTrafficProfile]:
        days = self._normalize_days(requested_days)
        return self._cached(f"profiles:{days}", lambda: self._load_profiles(days))

    def _load_profiles(self, days: int) -> dict[str, ModelTrafficProfile]:
        from_day = (self.today_local() - timedelta(days=days - 1)).isoformat()
        result: dict[str, ModelTrafficProfile] = {}
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(MODEL_TRAFFIC_DAILY).where(MODEL_TRAFFIC_DAILY.c.date >= from_day)
                )
                .mappings()
                .all()
            )
        for row in rows:
            daily = ModelTrafficProfile(
                attempts=int(row["attempts"] or 0),
                successes=int(row["successes"] or 0),
                failures=int(row["failures"] or 0),
                rate_limited=int(row["rate_limited"] or 0),
                region_blocked=int(row["region_blocked"] or 0),
                timeouts=int(row["timeouts"] or 0),
                total_latency_millis=int(row["total_latency_millis"] or 0),
                max_latency_millis=int(row["max_latency_millis"] or 0),
            )
            model_id = str(row["model_id"])
            result[model_id] = result.get(model_id, EMPTY_PROFILE).plus(daily)
        return result

    def breakdown_profiles(
        self, requested_days: int | None, raw_pool: str | None, raw_request_type: str | None
    ) -> dict[str, ModelTrafficProfile]:
        days = self._normalize_days(requested_days)
        pool = normalize_pool(raw_pool)
        request_type = normalize_request_type(raw_request_type)
        key = f"breakdown:{days}:{pool}:{request_type}"
        return self._cached(key, lambda: self._load_breakdown_profiles(days, pool, request_type))

    def _load_breakdown_profiles(
        self, days: int, pool: str, request_type: str
    ) -> dict[str, ModelTrafficProfile]:
        from_day = (self.today_local() - timedelta(days=days - 1)).isoformat()
        result: dict[str, ModelTrafficProfile] = {}
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(MODEL_TRAFFIC_BREAKDOWN_DAILY).where(
                        MODEL_TRAFFIC_BREAKDOWN_DAILY.c.date >= from_day
                    )
                )
                .mappings()
                .all()
            )
        for row in rows:
            if (
                str(row["pool"]).lower() != pool.lower()
                or str(row["request_type"]).lower() != request_type.lower()
            ):
                continue
            daily = ModelTrafficProfile(
                attempts=int(row["attempts"] or 0),
                successes=int(row["successes"] or 0),
                failures=int(row["failures"] or 0),
                rate_limited=int(row["rate_limited"] or 0),
                region_blocked=int(row["region_blocked"] or 0),
                timeouts=int(row["timeouts"] or 0),
                total_latency_millis=int(row["total_latency_millis"] or 0),
                max_latency_millis=int(row["max_latency_millis"] or 0),
            )
            model_id = str(row["model_id"])
            result[model_id] = result.get(model_id, EMPTY_PROFILE).plus(daily)
        return result

    def daily_traffic(self, requested_days: int | None = None) -> list[DailyTrafficPoint]:
        days = self._normalize_days(requested_days)
        from_day = (self.today_local() - timedelta(days=days - 1)).isoformat()
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(MODEL_TRAFFIC_DAILY).where(MODEL_TRAFFIC_DAILY.c.date >= from_day)
                )
                .mappings()
                .all()
            )
        grouped: dict[str, dict[str, int]] = {}
        for row in rows:
            key = str(row["date"])
            bucket = grouped.setdefault(
                key,
                {
                    "attempts": 0,
                    "successes": 0,
                    "failures": 0,
                    "rate_limited": 0,
                    "region_blocked": 0,
                    "timeouts": 0,
                    "total_latency_millis": 0,
                },
            )
            for field in bucket:
                bucket[field] += int(row[field] or 0)
        result = []
        for key in sorted(grouped):
            bucket = grouped[key]
            result.append(
                DailyTrafficPoint(
                    day=date.fromisoformat(key),
                    attempts=bucket["attempts"],
                    successes=bucket["successes"],
                    failures=bucket["failures"],
                    rate_limited=bucket["rate_limited"],
                    region_blocked=bucket["region_blocked"],
                    timeouts=bucket["timeouts"],
                    total_latency_millis=bucket["total_latency_millis"],
                )
            )
        return result

    def hourly_traffic(self, requested_days: int | None = None) -> list[HourlyTrafficPoint]:
        days = self._normalize_days(requested_days)
        start_local = datetime.combine(
            self.today_local() - timedelta(days=days - 1), datetime.min.time()
        )
        from_ms = self._local_to_ms(start_local)
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(MODEL_TRAFFIC_HOURLY)
                    .where(MODEL_TRAFFIC_HOURLY.c.hour_start >= from_ms)
                    .order_by(MODEL_TRAFFIC_HOURLY.c.hour_start)
                )
                .mappings()
                .all()
            )
        grouped: dict[int, HourlyTrafficPoint] = {}
        for row in rows:
            hour_ms = int(row["hour_start"])
            point = HourlyTrafficPoint(
                hour_start=self._ms_to_local(hour_ms),
                attempts=int(row["attempts"] or 0),
                successes=int(row["successes"] or 0),
                failures=int(row["failures"] or 0),
                rate_limited=int(row["rate_limited"] or 0),
                region_blocked=int(row["region_blocked"] or 0),
                timeouts=int(row["timeouts"] or 0),
                total_latency_millis=int(row["total_latency_millis"] or 0),
                max_latency_millis=int(row["max_latency_millis"] or 0),
                prompt_tokens=int(row["prompt_tokens"] or 0),
                completion_tokens=int(row["completion_tokens"] or 0),
                total_tokens=int(row["total_tokens"] or 0),
                usage_samples=int(row["usage_samples"] or 0),
                total_cost_usd=float(row["total_cost_usd"] or 0.0),
                histogram=tuple(int(row[column] or 0) for column in LATENCY_BUCKET_COLUMNS),
            )
            existing = grouped.get(hour_ms)
            grouped[hour_ms] = point if existing is None else existing.plus(point)
        return [grouped[key] for key in sorted(grouped)]

    def breakdown_summaries(self, requested_days: int | None = None) -> list[dict[str, Any]]:
        days = self._normalize_days(requested_days)
        from_day = (self.today_local() - timedelta(days=days - 1)).isoformat()
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(MODEL_TRAFFIC_BREAKDOWN_DAILY).where(
                        MODEL_TRAFFIC_BREAKDOWN_DAILY.c.date >= from_day
                    )
                )
                .mappings()
                .all()
            )
        grouped: dict[tuple[str, str], dict[str, Any]] = {}
        for row in rows:
            pool = str(row["pool"])
            request_type = str(row["request_type"])
            bucket = grouped.setdefault(
                (pool, request_type),
                {
                    "pool": pool,
                    "requestType": request_type,
                    "attempts": 0,
                    "successes": 0,
                    "failures": 0,
                    "rateLimited": 0,
                    "regionBlocked": 0,
                    "timeouts": 0,
                    "totalLatencyMillis": 0,
                    "maxLatencyMillis": 0,
                },
            )
            bucket["attempts"] += int(row["attempts"] or 0)
            bucket["successes"] += int(row["successes"] or 0)
            bucket["failures"] += int(row["failures"] or 0)
            bucket["rateLimited"] += int(row["rate_limited"] or 0)
            bucket["regionBlocked"] += int(row["region_blocked"] or 0)
            bucket["timeouts"] += int(row["timeouts"] or 0)
            bucket["totalLatencyMillis"] += int(row["total_latency_millis"] or 0)
            bucket["maxLatencyMillis"] = max(
                bucket["maxLatencyMillis"], int(row["max_latency_millis"] or 0)
            )
        result = []
        for bucket in grouped.values():
            attempts = bucket["attempts"]
            avg_latency = 0.0 if attempts == 0 else bucket["totalLatencyMillis"] / attempts
            result.append(
                {
                    **bucket,
                    "successRate": 0.0 if attempts == 0 else bucket["successes"] / attempts,
                    "rateLimitedRate": 0.0 if attempts == 0 else bucket["rateLimited"] / attempts,
                    "averageLatencyMillis": round(avg_latency * 10_000.0) / 10_000.0,
                }
            )
        result.sort(key=lambda item: (-item["attempts"], item["pool"], item["requestType"]))
        return result

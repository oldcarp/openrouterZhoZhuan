from __future__ import annotations

import re
import threading
import time
from dataclasses import dataclass
from datetime import datetime
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import delete, select, update
from sqlalchemy.exc import IntegrityError

from .config import Settings
from .db import API_KEYS, RELAY_POLICIES, USERS, Database, utc_now_ms
from .errors import ApiError

SCOPES = ("DEFAULT", "TENANT", "USER", "API_KEY")
DEFAULT_SCOPE_ID = "*"
DEFAULT_TENANT = "default"
SAFE_SCOPE_ID = re.compile(r"[A-Za-z0-9._:@-]+")
MAX_WEIGHT = 100.0
MIN_WEIGHT = 0.1


@dataclass(frozen=True)
class EffectivePolicy:
    daily_token_limit: int
    request_window_limit: int
    scheduling_priority_limit: int
    scheduling_weight: float


class PolicyService:
    """多级策略（DEFAULT → TENANT → USER → API_KEY）与本地 TTL 缓存（对应旧 PolicyService）。"""

    def __init__(self, database: Database, settings: Settings) -> None:
        self.database = database
        self.settings = settings
        self._cache: dict[str, tuple[float, EffectivePolicy]] = {}
        self._lock = threading.Lock()

    # ------------------------------------------------------------------ helpers
    def _tz(self) -> ZoneInfo:
        return ZoneInfo(self.settings.business_timezone)

    def _iso(self, epoch_ms: int | None) -> str | None:
        if epoch_ms is None:
            return None
        value = datetime.fromtimestamp(epoch_ms / 1000, tz=self._tz()).replace(tzinfo=None)
        return value.isoformat(timespec="seconds")

    def parse_scope(self, value: Any) -> str:
        scope = str(value or "").strip().upper()
        if scope not in SCOPES:
            raise ApiError.bad_request("不支持的 scopeType")
        return scope

    @staticmethod
    def _number(value: Any) -> int | float | None:
        if value is None or isinstance(value, bool):
            return None
        if isinstance(value, (int, float)):
            if isinstance(value, float) and value != value:  # NaN
                return None
            return value
        return None

    def _normalize_scope_id(self, scope: str, raw: Any) -> str:
        if scope == "DEFAULT":
            return DEFAULT_SCOPE_ID
        if not isinstance(raw, str) or not raw.strip():
            raise ApiError.bad_request("scopeId 不能为空")
        scope_id = raw.strip()
        if len(scope_id) > 128 or not SAFE_SCOPE_ID.fullmatch(scope_id):
            raise ApiError.bad_request("scopeId 格式不合法")
        return scope_id

    def _normalize_tenant(self, raw: Any) -> str:
        if not isinstance(raw, str) or not raw.strip():
            raise ApiError.bad_request("tenantId 不能为空")
        tenant = raw.strip()
        if len(tenant) > 128 or not SAFE_SCOPE_ID.fullmatch(tenant):
            raise ApiError.bad_request("tenantId 格式不合法")
        return tenant

    def _row_to_response(self, row: Any) -> dict[str, Any]:
        return {
            "id": row["id"],
            "scopeType": row["scope_type"],
            "scopeId": row["scope_id"],
            "dailyTokenLimit": row["daily_token_limit"],
            "requestWindowLimit": row["request_window_limit"],
            "schedulingPriorityLimit": row["scheduling_priority_limit"],
            "schedulingWeight": row["scheduling_weight"],
            "enabled": bool(row["enabled"]),
            "createdAt": self._iso(row["created_at"]),
            "updatedAt": self._iso(row["updated_at"]),
        }

    def _find_row(self, scope: str, scope_id: str) -> Any:
        with self.database.engine.connect() as conn:
            return (
                conn.execute(
                    select(RELAY_POLICIES).where(
                        RELAY_POLICIES.c.scope_type == scope,
                        RELAY_POLICIES.c.scope_id == scope_id,
                    )
                )
                .mappings()
                .first()
            )

    def _invalidate(self) -> None:
        with self._lock:
            self._cache.clear()

    # ---------------------------------------------------------------------- CRUD
    def list_policies(self) -> list[dict[str, Any]]:
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(RELAY_POLICIES).order_by(
                        RELAY_POLICIES.c.scope_type.asc(), RELAY_POLICIES.c.scope_id.asc()
                    )
                )
                .mappings()
                .all()
            )
        return [self._row_to_response(row) for row in rows]

    def find(self, scope: str, raw_scope_id: Any) -> dict[str, Any] | None:
        scope_id = self._normalize_scope_id(scope, raw_scope_id)
        row = self._find_row(scope, scope_id)
        return self._row_to_response(row) if row else None

    def get(self, scope: str, raw_scope_id: Any) -> dict[str, Any]:
        found = self.find(scope, raw_scope_id)
        if found is None:
            raise ApiError.not_found("策略不存在")
        return found

    @staticmethod
    def _validate_spec(spec: dict[str, Any]) -> dict[str, Any]:
        if not isinstance(spec, dict):
            raise ApiError.bad_request("策略内容不能为空")
        daily = spec.get("dailyTokenLimit")
        window = spec.get("requestWindowLimit")
        priority = spec.get("schedulingPriorityLimit")
        weight = spec.get("schedulingWeight")
        enabled = spec.get("enabled")
        if daily is not None:
            if isinstance(daily, bool) or not isinstance(daily, int):
                raise ApiError.bad_request("dailyTokenLimit 必须是整数")
            if daily < 0:
                raise ApiError.bad_request("dailyTokenLimit 不能小于 0")
        if window is not None:
            if isinstance(window, bool) or not isinstance(window, int):
                raise ApiError.bad_request("requestWindowLimit 必须是整数")
            if window < 0:
                raise ApiError.bad_request("requestWindowLimit 不能小于 0")
        if priority is not None:
            if isinstance(priority, bool) or not isinstance(priority, int):
                raise ApiError.bad_request("schedulingPriorityLimit 必须是整数")
            if priority < 0 or priority > 99:
                raise ApiError.bad_request("schedulingPriorityLimit 必须在 0 到 99 之间")
        if weight is not None:
            if isinstance(weight, bool) or not isinstance(weight, (int, float)):
                raise ApiError.bad_request("schedulingWeight 必须是数值")
            value = float(weight)
            if value != value or value in (float("inf"), float("-inf")):
                raise ApiError.bad_request("schedulingWeight 必须在 0.1 到 100.0 之间")
            if value < MIN_WEIGHT or value > MAX_WEIGHT:
                raise ApiError.bad_request("schedulingWeight 必须在 0.1 到 100.0 之间")
        if enabled is not None and not isinstance(enabled, bool):
            raise ApiError.bad_request("enabled 必须是布尔值")
        return {
            "dailyTokenLimit": daily,
            "requestWindowLimit": window,
            "schedulingPriorityLimit": priority,
            "schedulingWeight": float(weight) if weight is not None else None,
            "enabled": enabled,
        }

    def upsert(self, scope: str, raw_scope_id: Any, spec: dict[str, Any]) -> dict[str, Any]:
        if scope not in SCOPES:
            raise ApiError.bad_request("scopeType 不能为空")
        scope_id = self._normalize_scope_id(scope, raw_scope_id)
        cleaned = self._validate_spec(spec)
        now = utc_now_ms()
        values = {
            "daily_token_limit": cleaned["dailyTokenLimit"],
            "request_window_limit": cleaned["requestWindowLimit"],
            "scheduling_priority_limit": cleaned["schedulingPriorityLimit"],
            "scheduling_weight": cleaned["schedulingWeight"],
            "updated_at": now,
        }
        with self.database.engine.begin() as conn:
            existing = conn.execute(
                select(RELAY_POLICIES.c.id).where(
                    RELAY_POLICIES.c.scope_type == scope,
                    RELAY_POLICIES.c.scope_id == scope_id,
                )
            ).first()
            if existing:
                if cleaned["enabled"] is not None:
                    values["enabled"] = cleaned["enabled"]
                conn.execute(
                    update(RELAY_POLICIES)
                    .where(RELAY_POLICIES.c.id == existing[0])
                    .values(**values)
                )
            else:
                try:
                    with conn.begin_nested():
                        conn.execute(
                            RELAY_POLICIES.insert().values(
                                id=f"{scope}:{scope_id}",
                                scope_type=scope,
                                scope_id=scope_id,
                                enabled=True if cleaned["enabled"] is None else cleaned["enabled"],
                                created_at=now,
                                **values,
                            )
                        )
                except IntegrityError:
                    if cleaned["enabled"] is not None:
                        values["enabled"] = cleaned["enabled"]
                    conn.execute(
                        update(RELAY_POLICIES)
                        .where(
                            RELAY_POLICIES.c.scope_type == scope,
                            RELAY_POLICIES.c.scope_id == scope_id,
                        )
                        .values(**values)
                    )
        self._invalidate()
        return self.get(scope, scope_id)

    def delete(self, scope: str, raw_scope_id: Any) -> dict[str, Any]:
        scope_id = self._normalize_scope_id(scope, raw_scope_id)
        with self.database.engine.begin() as conn:
            result = conn.execute(
                delete(RELAY_POLICIES).where(
                    RELAY_POLICIES.c.scope_type == scope,
                    RELAY_POLICIES.c.scope_id == scope_id,
                )
            )
            if not result.rowcount:
                raise ApiError.not_found("策略不存在")
        self._invalidate()
        return {"deleted": True, "scope_type": scope, "scope_id": scope_id}

    def update_quota_limits(
        self, api_key_id: str, daily_token_limit: Any, request_window_limit: Any
    ) -> dict[str, Any]:
        if daily_token_limit is None and request_window_limit is None:
            raise ApiError.bad_request("dailyTokenLimit 和 requestWindowLimit 至少提供一个")
        if daily_token_limit is not None and (
            isinstance(daily_token_limit, bool)
            or not isinstance(daily_token_limit, int)
            or daily_token_limit < 0
        ):
            raise ApiError.bad_request("dailyTokenLimit 不能小于 0")
        if request_window_limit is not None and (
            isinstance(request_window_limit, bool)
            or not isinstance(request_window_limit, int)
            or request_window_limit < 0
        ):
            raise ApiError.bad_request("requestWindowLimit 不能小于 0")
        now = utc_now_ms()
        with self.database.engine.begin() as conn:
            row = (
                conn.execute(
                    select(RELAY_POLICIES)
                    .where(
                        RELAY_POLICIES.c.scope_type == "API_KEY",
                        RELAY_POLICIES.c.scope_id == api_key_id,
                    )
                    .with_for_update()
                )
                .mappings()
                .first()
            )
            if row is None:
                values: dict[str, Any] = {
                    "id": f"API_KEY:{api_key_id}",
                    "scope_type": "API_KEY",
                    "scope_id": api_key_id,
                    "enabled": True,
                    "created_at": now,
                    "updated_at": now,
                }
                if daily_token_limit is not None:
                    values["daily_token_limit"] = daily_token_limit
                if request_window_limit is not None:
                    values["request_window_limit"] = request_window_limit
                conn.execute(RELAY_POLICIES.insert().values(**values))
            else:
                updates: dict[str, Any] = {"updated_at": now}
                if daily_token_limit is not None:
                    updates["daily_token_limit"] = daily_token_limit
                if request_window_limit is not None:
                    updates["request_window_limit"] = request_window_limit
                conn.execute(
                    update(RELAY_POLICIES).where(RELAY_POLICIES.c.id == row["id"]).values(**updates)
                )
        self._invalidate()
        return self.get("API_KEY", api_key_id)

    def assign_tenant(self, user_id: str, raw_tenant_id: Any) -> dict[str, Any]:
        tenant_id = self._normalize_tenant(raw_tenant_id)
        with self.database.engine.begin() as conn:
            result = conn.execute(
                update(USERS).where(USERS.c.id == user_id).values(tenant_id=tenant_id)
            )
            if not result.rowcount:
                raise ApiError.not_found("用户不存在")
        self._invalidate()
        return {"user_id": user_id, "tenant_id": tenant_id}

    # ------------------------------------------------------------------ effective
    def defaults(self) -> EffectivePolicy:
        priority = int(self.settings.relay_policy_default_scheduling_priority)
        weight = float(self.settings.relay_policy_default_scheduling_weight)
        if weight != weight or weight <= 0.0:
            weight = 1.0
        return EffectivePolicy(
            daily_token_limit=max(0, int(self.settings.relay_quota_default_daily_token_limit)),
            request_window_limit=max(
                0, int(self.settings.relay_quota_default_request_window_limit)
            ),
            scheduling_priority_limit=min(99, max(0, priority)),
            scheduling_weight=weight,
        )

    def _apply(self, base: EffectivePolicy, row: Any) -> EffectivePolicy:
        if row is None or not row["enabled"]:
            return base
        daily = base.daily_token_limit
        if row["daily_token_limit"] is not None:
            daily = max(0, int(row["daily_token_limit"]))
        window = base.request_window_limit
        if row["request_window_limit"] is not None:
            window = max(0, int(row["request_window_limit"]))
        priority = base.scheduling_priority_limit
        if row["scheduling_priority_limit"] is not None:
            priority = min(99, max(0, int(row["scheduling_priority_limit"])))
        weight = base.scheduling_weight
        raw_weight = row["scheduling_weight"]
        if raw_weight is not None:
            candidate = float(raw_weight)
            if candidate == candidate and candidate not in (float("inf"), float("-inf")):
                if candidate > 0.0:
                    weight = candidate
        return EffectivePolicy(daily, window, priority, weight)

    def _load_effective(self, api_key_id: str) -> EffectivePolicy:
        effective = self.defaults()
        effective = self._apply(effective, self._find_row("DEFAULT", DEFAULT_SCOPE_ID))
        with self.database.engine.connect() as conn:
            key_row = (
                conn.execute(select(API_KEYS.c.user_id).where(API_KEYS.c.id == api_key_id))
                .mappings()
                .first()
            )
            if key_row:
                user_row = (
                    conn.execute(
                        select(USERS.c.id, USERS.c.tenant_id).where(
                            USERS.c.id == key_row["user_id"]
                        )
                    )
                    .mappings()
                    .first()
                )
                if user_row:
                    tenant = (
                        str(user_row["tenant_id"]).strip()
                        if user_row["tenant_id"] and str(user_row["tenant_id"]).strip()
                        else DEFAULT_TENANT
                    )
                    effective = self._apply(effective, self._find_row("TENANT", tenant))
                    effective = self._apply(effective, self._find_row("USER", user_row["id"]))
        effective = self._apply(effective, self._find_row("API_KEY", api_key_id))
        return effective

    def resolve_for_api_key(self, api_key_id: str | None) -> EffectivePolicy:
        if not api_key_id or not str(api_key_id).strip():
            return self.defaults()
        key = str(api_key_id)
        ttl = max(0, int(self.settings.relay_policy_cache_seconds))
        if ttl <= 0:
            return self._load_effective(key)
        now = time.monotonic()
        with self._lock:
            cached = self._cache.get(key)
            if cached and cached[0] > now:
                return cached[1]
        effective = self._load_effective(key)
        with self._lock:
            self._cache[key] = (now + ttl, effective)
        return effective

    def effective_policy_for_admin(self, api_key_id: str) -> dict[str, Any]:
        with self.database.engine.connect() as conn:
            exists = conn.execute(
                select(API_KEYS.c.id).where(API_KEYS.c.id == api_key_id)
            ).first()
        if not exists:
            raise ApiError.not_found("API Key 不存在")
        with self._lock:
            self._cache.pop(api_key_id, None)
        effective = self.resolve_for_api_key(api_key_id)
        return {
            "apiKeyId": api_key_id,
            "dailyTokenLimit": effective.daily_token_limit,
            "requestWindowLimit": effective.request_window_limit,
            "schedulingPriorityLimit": effective.scheduling_priority_limit,
            "schedulingWeight": effective.scheduling_weight,
        }

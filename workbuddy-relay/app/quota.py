from __future__ import annotations

import hashlib
from datetime import datetime
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import case, delete, func, select, update
from sqlalchemy.exc import IntegrityError

from .config import Settings
from .db import API_KEY_QUOTAS, Database
from .errors import ApiError
from .policy import EffectivePolicy


class QuotaService:
    def __init__(
        self,
        database: Database,
        settings: Settings,
        policies: Any | None = None,
    ) -> None:
        self.database = database
        self.settings = settings
        self.policies = policies

    def _effective(self, api_key_id: str) -> EffectivePolicy:
        if self.policies is not None:
            return self.policies.resolve_for_api_key(api_key_id)
        weight = float(self.settings.relay_policy_default_scheduling_weight)
        if weight != weight or weight <= 0.0:
            weight = 1.0
        return EffectivePolicy(
            daily_token_limit=max(0, int(self.settings.relay_quota_default_daily_token_limit)),
            request_window_limit=max(
                0, int(self.settings.relay_quota_default_request_window_limit)
            ),
            scheduling_priority_limit=min(
                99, max(0, int(self.settings.relay_policy_default_scheduling_priority))
            ),
            scheduling_weight=weight,
        )

    def business_date(self) -> str:
        return datetime.now(ZoneInfo(self.settings.business_timezone)).date().isoformat()

    def used_total(self, api_key_id: str) -> int:
        today = self.business_date()
        with self.database.engine.connect() as conn:
            value = conn.execute(
                select(func.coalesce(func.sum(API_KEY_QUOTAS.c.used_tokens), 0)).where(
                    API_KEY_QUOTAS.c.api_key_id == api_key_id,
                    API_KEY_QUOTAS.c.date == today,
                )
            ).scalar_one()
        return int(value or 0)

    def request_count(self, api_key_id: str) -> int:
        today = self.business_date()
        with self.database.engine.connect() as conn:
            value = conn.execute(
                select(func.coalesce(func.sum(API_KEY_QUOTAS.c.request_window_used), 0)).where(
                    API_KEY_QUOTAS.c.api_key_id == api_key_id,
                    API_KEY_QUOTAS.c.date == today,
                )
            ).scalar_one()
        return int(value or 0)

    def used_for_model(self, api_key_id: str, model_id: str) -> int:
        today = self.business_date()
        with self.database.engine.connect() as conn:
            value = conn.execute(
                select(func.coalesce(func.sum(API_KEY_QUOTAS.c.used_tokens), 0)).where(
                    API_KEY_QUOTAS.c.api_key_id == api_key_id,
                    API_KEY_QUOTAS.c.model_id == model_id,
                    API_KEY_QUOTAS.c.date == today,
                )
            ).scalar_one()
        return int(value or 0)

    def has_quota(
        self, api_key_id: str, estimated_tokens: int, model_id: str | None = None
    ) -> bool:
        policy = self._effective(api_key_id)
        limit = policy.daily_token_limit
        if limit > 0 and self.used_total(api_key_id) + max(0, estimated_tokens) > limit:
            return False
        window_limit = policy.request_window_limit
        if window_limit > 0 and self.request_count(api_key_id) >= window_limit:
            return False
        return True

    def record(self, api_key_id: str, model_id: str, tokens: int) -> tuple[int, int]:
        safe_tokens = max(0, tokens)
        today = self.business_date()
        policy = self._effective(api_key_id)
        limit = policy.daily_token_limit
        window_limit = policy.request_window_limit
        row_id = hashlib.sha256(f"{api_key_id}\0{model_id}\0{today}".encode()).hexdigest()
        next_used = API_KEY_QUOTAS.c.used_tokens + safe_tokens
        if limit > 0:
            next_used = case((next_used > limit, limit), else_=next_used)
        values = {
            "used_tokens": next_used,
            "token_limit": limit,
            "request_window_limit": window_limit,
            "request_window_used": API_KEY_QUOTAS.c.request_window_used + 1,
        }
        filters = (
            API_KEY_QUOTAS.c.api_key_id == api_key_id,
            API_KEY_QUOTAS.c.model_id == model_id,
            API_KEY_QUOTAS.c.date == today,
        )
        with self.database.engine.begin() as conn:
            result = conn.execute(update(API_KEY_QUOTAS).where(*filters).values(**values))
            if result.rowcount == 0:
                try:
                    with conn.begin_nested():
                        conn.execute(
                            API_KEY_QUOTAS.insert().values(
                                id=row_id,
                                api_key_id=api_key_id,
                                date=today,
                                model_id=model_id,
                                token_limit=limit,
                                used_tokens=min(limit, safe_tokens) if limit > 0 else safe_tokens,
                                request_window_limit=window_limit,
                                request_window_used=1,
                            )
                        )
                except IntegrityError:
                    conn.execute(update(API_KEY_QUOTAS).where(*filters).values(**values))
        return self.used_total(api_key_id), limit

    @staticmethod
    def estimate_tokens(messages: list[dict]) -> int:
        total = 0
        for message in messages:
            content = message.get("content")
            if isinstance(content, str):
                total += len(content) // 4 + 8
            elif isinstance(content, list):
                text = " ".join(
                    str(part.get("text") or "")
                    for part in content
                    if isinstance(part, dict) and part.get("type") == "text"
                )
                total += len(text) // 4 + 8
            else:
                total += 8
        return max(1, total)

    def admin_snapshot(self, api_key_id: str) -> dict[str, Any]:
        policy = self._effective(api_key_id)
        today = self.business_date()
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(API_KEY_QUOTAS)
                    .where(
                        API_KEY_QUOTAS.c.api_key_id == api_key_id,
                        API_KEY_QUOTAS.c.date == today,
                    )
                    .order_by(API_KEY_QUOTAS.c.model_id)
                )
                .mappings()
                .all()
            )
        items = [
            {
                "modelId": row["model_id"],
                "usedTokens": int(row["used_tokens"] or 0),
                "tokenLimit": int(row["token_limit"] or 0),
                "requestWindowUsed": int(row["request_window_used"] or 0),
                "requestWindowLimit": int(row["request_window_limit"] or 0),
            }
            for row in rows
        ]
        return {
            "apiKeyId": api_key_id,
            "dailyTokenLimit": int(policy.daily_token_limit),
            "requestWindowLimit": int(policy.request_window_limit),
            "schedulingPriorityLimit": int(policy.scheduling_priority_limit),
            "schedulingWeight": float(policy.scheduling_weight),
            "totalUsedTokens": sum(item["usedTokens"] for item in items),
            "totalRequests": sum(item["requestWindowUsed"] for item in items),
            "items": items,
        }

    def admin_reset_today(self, api_key_id: str) -> int:
        today = self.business_date()
        with self.database.engine.begin() as conn:
            result = conn.execute(
                delete(API_KEY_QUOTAS).where(
                    API_KEY_QUOTAS.c.api_key_id == api_key_id,
                    API_KEY_QUOTAS.c.date == today,
                )
            )
        return int(result.rowcount or 0)

    def admin_quota_adjust(
        self,
        api_key_id: str,
        daily_token_limit: Any,
        request_window_limit: Any,
        reset_today: bool,
    ) -> dict[str, Any]:
        if daily_token_limit is None and request_window_limit is None and not reset_today:
            raise ApiError.bad_request("必须调整额度或指定 resetToday=true")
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
        if daily_token_limit is not None or request_window_limit is not None:
            if self.policies is None:
                raise ApiError.unavailable("策略服务不可用")
            self.policies.update_quota_limits(api_key_id, daily_token_limit, request_window_limit)
        if reset_today:
            self.admin_reset_today(api_key_id)
        return self.admin_snapshot(api_key_id)

    def require_quota(self, api_key_id: str, tokens: int, model_id: str | None = None) -> None:
        if not self.has_quota(api_key_id, tokens, model_id=model_id):
            raise ApiError.rate_limited("API Key 当日额度不足")

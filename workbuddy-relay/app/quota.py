from __future__ import annotations

import hashlib
from datetime import datetime
from zoneinfo import ZoneInfo

from sqlalchemy import case, func, select, update
from sqlalchemy.exc import IntegrityError

from .config import Settings
from .db import API_KEY_QUOTAS, Database
from .errors import ApiError


class QuotaService:
    def __init__(self, database: Database, settings: Settings) -> None:
        self.database = database
        self.settings = settings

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

    def has_quota(self, api_key_id: str, estimated_tokens: int) -> bool:
        limit = self.settings.relay_quota_default_daily_token_limit
        if limit <= 0:
            return True
        return self.used_total(api_key_id) + max(0, estimated_tokens) <= limit

    def record(self, api_key_id: str, model_id: str, tokens: int) -> tuple[int, int]:
        safe_tokens = max(0, tokens)
        today = self.business_date()
        limit = self.settings.relay_quota_default_daily_token_limit
        row_id = hashlib.sha256(f"{api_key_id}\0{model_id}\0{today}".encode()).hexdigest()
        next_used = API_KEY_QUOTAS.c.used_tokens + safe_tokens
        if limit > 0:
            next_used = case((next_used > limit, limit), else_=next_used)
        values = {
            "used_tokens": next_used,
            "token_limit": limit,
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
                                request_window_limit=0,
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

    def require_quota(self, api_key_id: str, tokens: int) -> None:
        if not self.has_quota(api_key_id, tokens):
            raise ApiError.rate_limited("API Key 当日额度不足")

from __future__ import annotations

import json
import math
from typing import Any

from sqlalchemy import func, select

from .auth import Identity
from .db import MANAGEMENT_AUDIT, Database, utc_now_ms

MAX_PAGE_SIZE = 100
SENSITIVE_DETAIL_KEYS = {
    "access_key",
    "apikey",
    "api_key",
    "authorization",
    "password",
    "secret",
    "secret_key",
    "session_token",
    "token",
}


class ManagementAuditService:
    def __init__(self, database: Database) -> None:
        self.database = database

    def record(
        self,
        identity: Identity,
        action: str,
        target_type: str,
        target_id: str | None,
        details: dict[str, Any] | None = None,
    ) -> None:
        detail_json = json.dumps(
            self._sanitize(details or {}),
            ensure_ascii=False,
            separators=(",", ":"),
        )
        with self.database.engine.begin() as conn:
            conn.execute(
                MANAGEMENT_AUDIT.insert().values(
                    created_at=utc_now_ms(),
                    actor_user_id=identity.user_id if identity is not None else None,
                    actor_api_key_id=identity.api_key_id if identity is not None else None,
                    action=self._truncate(action, 64, "unknown"),
                    target_type=self._truncate(target_type, 32, "UNKNOWN"),
                    target_id=self._truncate(target_id, 128, None),
                    detail_json=detail_json,
                )
            )

    def search(
        self,
        *,
        actor_user_id: str | None = None,
        action: str | None = None,
        target_type: str | None = None,
        page: int = 0,
        size: int = 20,
    ) -> dict[str, Any]:
        normalized_page = max(0, page)
        normalized_size = min(MAX_PAGE_SIZE, max(1, size))
        conditions = []
        if actor_user_id and actor_user_id.strip():
            conditions.append(MANAGEMENT_AUDIT.c.actor_user_id == actor_user_id.strip())
        if action and action.strip():
            conditions.append(MANAGEMENT_AUDIT.c.action == action.strip())
        if target_type and target_type.strip():
            conditions.append(MANAGEMENT_AUDIT.c.target_type == target_type.strip())

        count_query = select(func.count()).select_from(MANAGEMENT_AUDIT)
        query = select(MANAGEMENT_AUDIT)
        for condition in conditions:
            count_query = count_query.where(condition)
            query = query.where(condition)
        query = (
            query.order_by(MANAGEMENT_AUDIT.c.created_at.desc(), MANAGEMENT_AUDIT.c.id.desc())
            .offset(normalized_page * normalized_size)
            .limit(normalized_size)
        )
        with self.database.engine.connect() as conn:
            total = int(conn.execute(count_query).scalar_one())
            rows = conn.execute(query).mappings().all()
        return {
            "page": normalized_page,
            "size": normalized_size,
            "totalElements": total,
            "totalPages": math.ceil(total / normalized_size) if total else 0,
            "items": [self._to_api(row) for row in rows],
        }

    @classmethod
    def _to_api(cls, row: Any) -> dict[str, Any]:
        return {
            "id": row["id"],
            "actorUserId": row["actor_user_id"],
            "actorApiKeyId": row["actor_api_key_id"],
            "action": row["action"],
            "targetType": row["target_type"],
            "targetId": row["target_id"],
            "details": cls._load_details(row["detail_json"]),
            "createdAt": row["created_at"],
        }

    @classmethod
    def _load_details(cls, raw: str | None) -> dict[str, Any]:
        if not raw:
            return {}
        try:
            value = json.loads(raw)
        except json.JSONDecodeError:
            return {"raw": raw}
        return value if isinstance(value, dict) else {"raw": raw}

    @classmethod
    def _sanitize(cls, value: Any) -> Any:
        if isinstance(value, dict):
            result: dict[str, Any] = {}
            for key, item in value.items():
                normalized = str(key).strip().lower()
                if normalized in SENSITIVE_DETAIL_KEYS:
                    result[str(key)] = "[REDACTED]"
                else:
                    result[str(key)] = cls._sanitize(item)
            return result
        if isinstance(value, list):
            return [cls._sanitize(item) for item in value]
        return value

    @staticmethod
    def _truncate(value: str | None, max_length: int, fallback: str | None) -> str | None:
        if value is None or not value.strip():
            return fallback
        trimmed = value.strip()
        return trimmed[:max_length]

from __future__ import annotations

import json
import uuid
from dataclasses import dataclass
from typing import Any

from sqlalchemy import select

from .config import Settings
from .db import SESSIONS, Database, utc_now_ms
from .errors import ApiError


@dataclass
class SessionTurn:
    session_id: str
    effective_messages: list[dict[str, Any]]
    exists: bool


class SessionService:
    def __init__(self, database: Database, settings: Settings) -> None:
        self.database = database
        self.settings = settings

    def create(self, user_id: str, api_key_id: str, title: str | None = None) -> dict:
        session_id = "s-" + str(uuid.uuid4())
        now = utc_now_ms()
        expires_at = now + self.settings.relay_session_retention_days * 86_400_000
        with self.database.engine.begin() as conn:
            conn.execute(
                SESSIONS.insert().values(
                    id=session_id,
                    user_id=user_id,
                    api_key_id=api_key_id,
                    title=title,
                    current_model="",
                    status="active",
                    messages_json="[]",
                    message_count=0,
                    created_at=now,
                    updated_at=now,
                    expires_at=expires_at,
                )
            )
        return self.get(session_id, user_id)

    def list_sessions(self, user_id: str) -> list[dict]:
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(SESSIONS)
                    .where(SESSIONS.c.user_id == user_id)
                    .order_by(SESSIONS.c.updated_at.desc())
                )
                .mappings()
                .all()
            )
        return [self._to_api(row) for row in rows]

    def get(self, session_id: str, user_id: str) -> dict:
        with self.database.engine.connect() as conn:
            row = (
                conn.execute(
                    select(SESSIONS).where(
                        SESSIONS.c.id == session_id,
                        SESSIONS.c.user_id == user_id,
                    )
                )
                .mappings()
                .first()
            )
        if not row:
            raise ApiError.not_found("会话不存在")
        return self._to_api(row)

    def prepare(
        self,
        session_id: str | None,
        incoming_messages: list[dict[str, Any]],
        user_id: str,
        api_key_id: str,
    ) -> SessionTurn:
        requested_id = session_id.strip() if session_id and session_id.strip() else None
        if requested_id:
            with self.database.engine.connect() as conn:
                row = (
                    conn.execute(select(SESSIONS).where(SESSIONS.c.id == requested_id))
                    .mappings()
                    .first()
                )
            if row:
                if row["user_id"] != user_id:
                    raise ApiError.not_found("会话不存在")
                stored = self._load_messages(row["messages_json"])
                merged = self.merge_messages(stored, incoming_messages)
                return SessionTurn(requested_id, merged, True)
            return SessionTurn(requested_id, list(incoming_messages), False)
        new_id = "s-" + str(uuid.uuid4())
        return SessionTurn(new_id, list(incoming_messages), False)

    def complete(
        self,
        turn: SessionTurn,
        user_id: str,
        api_key_id: str,
        model_id: str,
        upstream_model: str | None,
        content: str | None,
    ) -> None:
        assistant = {
            "role": "assistant",
            "content": content if content and content.strip() else "[无正文]",
            "model": model_id,
            "upstream_model": upstream_model or model_id,
        }
        messages = [*turn.effective_messages, assistant]
        now = utc_now_ms()
        expires_at = now + self.settings.relay_session_retention_days * 86_400_000
        encoded = json.dumps(messages, ensure_ascii=False, separators=(",", ":"))
        with self.database.engine.begin() as conn:
            existing = conn.execute(
                select(SESSIONS.c.id).where(SESSIONS.c.id == turn.session_id)
            ).first()
            if existing:
                conn.execute(
                    SESSIONS.update()
                    .where(SESSIONS.c.id == turn.session_id)
                    .values(
                        current_model=model_id,
                        messages_json=encoded,
                        message_count=len(messages),
                        updated_at=now,
                        expires_at=expires_at,
                    )
                )
            else:
                conn.execute(
                    SESSIONS.insert().values(
                        id=turn.session_id,
                        user_id=user_id,
                        api_key_id=api_key_id,
                        title=self._default_title(turn.effective_messages),
                        current_model=model_id,
                        status="active",
                        messages_json=encoded,
                        message_count=len(messages),
                        created_at=now,
                        updated_at=now,
                        expires_at=expires_at,
                    )
                )

    @staticmethod
    def merge_messages(stored: list[dict], incoming: list[dict]) -> list[dict]:
        if not stored:
            return list(incoming)
        common = 0
        limit = min(len(stored), len(incoming))
        while common < limit and SessionService._same_message(stored[common], incoming[common]):
            common += 1
        if common == len(stored):
            return [*stored, *incoming[common:]]
        if len(incoming) == 1:
            return [*stored, *incoming]
        if common == len(incoming):
            return list(stored)
        if common > 0:
            return list(incoming)
        return [*stored, *incoming]

    @staticmethod
    def _same_message(left: dict, right: dict) -> bool:
        return left.get("role") == right.get("role") and left.get("content") == right.get("content")

    @staticmethod
    def _load_messages(raw: str | None) -> list[dict]:
        if not raw:
            return []
        try:
            value = json.loads(raw)
        except json.JSONDecodeError:
            return []
        return value if isinstance(value, list) else []

    @staticmethod
    def _default_title(messages: list[dict]) -> str | None:
        for message in messages:
            if message.get("role") == "user" and isinstance(message.get("content"), str):
                content = message["content"].strip()
                if content:
                    return content[:80]
        return None

    @staticmethod
    def _to_api(row) -> dict:
        return {
            "id": row["id"],
            "userId": row["user_id"],
            "apiKeyId": row["api_key_id"],
            "title": row["title"],
            "currentModel": row["current_model"],
            "status": row["status"],
            "messages": SessionService._load_messages(row["messages_json"]),
            "messageCount": row["message_count"],
            "createdAt": row["created_at"],
            "updatedAt": row["updated_at"],
            "expiresAt": row["expires_at"],
        }

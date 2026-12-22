from __future__ import annotations

import json
import math
import uuid
from dataclasses import dataclass
from typing import Any

from sqlalchemy import delete, func, or_, select

from .config import Settings
from .db import ARCHIVED_SESSIONS, SESSIONS, Database, utc_now_ms
from .errors import ApiError

MAX_PAGE_SIZE = 100
MAX_CLEANUP_LIMIT = 1000


@dataclass
class SessionTurn:
    session_id: str
    effective_messages: list[dict[str, Any]]
    exists: bool
    compact: bool = False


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
            active_rows = (
                conn.execute(select(SESSIONS).where(SESSIONS.c.user_id == user_id))
                .mappings()
                .all()
            )
            archived_rows = (
                conn.execute(
                    select(ARCHIVED_SESSIONS).where(ARCHIVED_SESSIONS.c.user_id == user_id)
                )
                .mappings()
                .all()
            )
        items = [self._to_api(row) for row in active_rows]
        items.extend(self._to_api(row, archived=True) for row in archived_rows)
        return sorted(items, key=lambda item: item["updatedAt"], reverse=True)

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
            if row:
                return self._to_api(row)
            archived = (
                conn.execute(
                    select(ARCHIVED_SESSIONS).where(
                        ARCHIVED_SESSIONS.c.id == session_id,
                        ARCHIVED_SESSIONS.c.user_id == user_id,
                    )
                )
                .mappings()
                .first()
            )
        if not archived:
            raise ApiError.not_found("会话不存在")
        return self._to_api(archived, archived=True)

    def prepare(
        self,
        session_id: str | None,
        incoming_messages: list[dict[str, Any]],
        user_id: str,
        api_key_id: str,
        compact: bool = False,
    ) -> SessionTurn:
        requested_id = session_id.strip() if session_id and session_id.strip() else None
        if requested_id:
            with self.database.engine.connect() as conn:
                row = (
                    conn.execute(select(SESSIONS).where(SESSIONS.c.id == requested_id))
                    .mappings()
                    .first()
                )
                archived = None
                if row is None:
                    archived = (
                        conn.execute(
                            select(ARCHIVED_SESSIONS).where(
                                ARCHIVED_SESSIONS.c.id == requested_id
                            )
                        )
                        .mappings()
                        .first()
                    )
            stored_row = row or archived
            if stored_row:
                if stored_row["user_id"] != user_id:
                    raise ApiError.not_found("会话不存在")
                stored = self._load_messages(stored_row["messages_json"])
                merged = self.merge_messages(stored, incoming_messages)
                return SessionTurn(requested_id, merged, True, compact)
            return SessionTurn(requested_id, list(incoming_messages), False, compact)
        new_id = "s-" + str(uuid.uuid4())
        return SessionTurn(new_id, list(incoming_messages), False, True)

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
        snapshot, encoded = self._snapshot_payload(turn, messages)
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
                        message_count=len(snapshot),
                        updated_at=now,
                        expires_at=expires_at,
                    )
                )
                return
            archived = (
                conn.execute(
                    select(ARCHIVED_SESSIONS).where(ARCHIVED_SESSIONS.c.id == turn.session_id)
                )
                .mappings()
                .first()
            )
            created_at = archived["created_at"] if archived else now
            title = archived["title"] if archived else self._default_title(turn.effective_messages)
            restored_api_key_id = (
                archived["api_key_id"] if archived and archived["api_key_id"] else api_key_id
            )
            if archived:
                conn.execute(
                    delete(ARCHIVED_SESSIONS).where(ARCHIVED_SESSIONS.c.id == turn.session_id)
                )
            conn.execute(
                SESSIONS.insert().values(
                    id=turn.session_id,
                    user_id=user_id,
                    api_key_id=restored_api_key_id,
                    title=title,
                    current_model=model_id,
                    status="active",
                    messages_json=encoded,
                    message_count=len(snapshot),
                    created_at=created_at,
                    updated_at=now,
                    expires_at=expires_at,
                )
            )

    def _snapshot_payload(
        self, turn: SessionTurn, messages: list[dict[str, Any]]
    ) -> tuple[list[dict[str, Any]], str]:
        """按保留策略压缩会话快照（不影响本次已发送给上游的上下文）。"""
        if turn.compact:
            max_messages = self.settings.relay_session_implicit_max_messages
            max_bytes = self.settings.relay_session_implicit_max_bytes
        else:
            max_messages = self.settings.relay_session_max_messages
            max_bytes = self.settings.relay_session_max_bytes
        kept = list(messages[-max_messages:]) if len(messages) > max_messages else list(messages)
        encoded = json.dumps(kept, ensure_ascii=False, separators=(",", ":"))

        def size(text: str) -> int:
            return len(text.encode("utf-8"))

        while len(kept) > 1 and size(encoded) > max_bytes:
            kept.pop(0)
            encoded = json.dumps(kept, ensure_ascii=False, separators=(",", ":"))
        if size(encoded) > max_bytes:
            last = dict(kept[-1])
            content = last.get("content")
            if isinstance(content, str):
                overflow = size(encoded) - max_bytes
                budget = max(64, len(content) - overflow - 64)
                if budget < len(content):
                    head = budget // 2
                    tail = budget - head
                    marker = "\n…[会话快照截断]…\n"
                    last["content"] = content[:head] + marker + content[-tail:]
                    last.pop("tool_calls", None)
                    last.pop("function_call", None)
                    kept = [last]
                    encoded = json.dumps(kept, ensure_ascii=False, separators=(",", ":"))
            if size(encoded) > max_bytes:
                role = str(last.get("role") or "assistant")
                minimal: dict[str, Any] = {
                    "role": role,
                    "content": "[会话内容过长，快照已按保留策略省略]",
                }
                for key in ("model", "upstream_model", "tool_call_id"):
                    if last.get(key):
                        minimal[key] = last[key]
                kept = [minimal]
                encoded = json.dumps(kept, ensure_ascii=False, separators=(",", ":"))
        return kept, encoded

    def maintain(self, now_ms: int | None = None, batch_size: int | None = None) -> dict[str, int]:
        now = now_ms if now_ms is not None else utc_now_ms()
        size = min(
            MAX_CLEANUP_LIMIT,
            max(1, batch_size or self.settings.relay_session_archive_batch_size),
        )
        expired_active = self._delete_expired(SESSIONS, now)
        expired_archived = self._delete_expired(ARCHIVED_SESSIONS, now)
        archived = 0
        archive_after_days = self.settings.relay_session_archive_after_days
        if archive_after_days > 0:
            cutoff = now - archive_after_days * 86_400_000
            for _ in range(1000):
                progressed = self._archive_batch(cutoff, now, size)
                archived += progressed
                if progressed < size:
                    break
        return {
            "archived": archived,
            "expiredActive": expired_active,
            "expiredArchived": expired_archived,
        }

    def _delete_expired(self, table, now: int) -> int:
        with self.database.engine.begin() as conn:
            result = conn.execute(delete(table).where(table.c.expires_at <= now))
        return int(result.rowcount or 0)

    def _archive_batch(self, cutoff: int, now: int, limit: int) -> int:
        with self.database.engine.begin() as conn:
            rows = (
                conn.execute(
                    select(SESSIONS)
                    .where(
                        SESSIONS.c.status == "active",
                        SESSIONS.c.updated_at <= cutoff,
                        or_(SESSIONS.c.expires_at.is_(None), SESSIONS.c.expires_at > now),
                    )
                    .order_by(SESSIONS.c.updated_at.asc())
                    .limit(limit)
                )
                .mappings()
                .all()
            )
            archived_count = 0
            for row in rows:
                deleted = conn.execute(
                    delete(SESSIONS).where(
                        SESSIONS.c.id == row["id"],
                        SESSIONS.c.status == "active",
                        SESSIONS.c.updated_at == row["updated_at"],
                    )
                )
                if deleted.rowcount != 1:
                    continue
                conn.execute(
                    ARCHIVED_SESSIONS.insert().values(
                        id=row["id"],
                        user_id=row["user_id"],
                        api_key_id=row["api_key_id"],
                        title=row["title"],
                        current_model=row["current_model"],
                        messages_json=row["messages_json"],
                        message_count=row["message_count"],
                        created_at=row["created_at"],
                        updated_at=row["updated_at"],
                        expires_at=row["expires_at"],
                        archived_at=now,
                    )
                )
                archived_count += 1
        return archived_count

    def list_archived(
        self,
        user_id: str | None = None,
        page: int = 0,
        size: int = 20,
    ) -> dict[str, Any]:
        normalized_page = max(0, page)
        normalized_size = min(MAX_PAGE_SIZE, max(1, size))
        conditions = []
        if user_id and user_id.strip():
            conditions.append(ARCHIVED_SESSIONS.c.user_id == user_id.strip())
        count_query = select(func.count()).select_from(ARCHIVED_SESSIONS)
        query = select(ARCHIVED_SESSIONS)
        for condition in conditions:
            count_query = count_query.where(condition)
            query = query.where(condition)
        query = (
            query.order_by(ARCHIVED_SESSIONS.c.archived_at.desc())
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
            "items": [self._archived_summary(row) for row in rows],
        }

    def get_archived(self, session_id: str) -> dict:
        with self.database.engine.connect() as conn:
            row = (
                conn.execute(
                    select(ARCHIVED_SESSIONS).where(ARCHIVED_SESSIONS.c.id == session_id)
                )
                .mappings()
                .first()
            )
        if not row:
            raise ApiError.not_found("归档会话不存在")
        return self._to_api(row, archived=True)

    def restore_archived(self, session_id: str) -> dict:
        now = utc_now_ms()
        expires_at = now + self.settings.relay_session_retention_days * 86_400_000
        with self.database.engine.begin() as conn:
            archived = (
                conn.execute(
                    select(ARCHIVED_SESSIONS).where(ARCHIVED_SESSIONS.c.id == session_id)
                )
                .mappings()
                .first()
            )
            if not archived:
                raise ApiError.not_found("归档会话不存在")
            active_exists = conn.execute(
                select(SESSIONS.c.id).where(SESSIONS.c.id == session_id)
            ).first()
            if active_exists:
                raise ApiError.conflict("活跃会话已存在，无法重复恢复")
            conn.execute(
                SESSIONS.insert().values(
                    id=archived["id"],
                    user_id=archived["user_id"],
                    api_key_id=archived["api_key_id"],
                    title=archived["title"],
                    current_model=archived["current_model"],
                    status="active",
                    messages_json=archived["messages_json"],
                    message_count=archived["message_count"],
                    created_at=archived["created_at"],
                    updated_at=now,
                    expires_at=expires_at,
                )
            )
            conn.execute(delete(ARCHIVED_SESSIONS).where(ARCHIVED_SESSIONS.c.id == session_id))
        return self.get(session_id, archived["user_id"])

    def cleanup_archived(
        self,
        archived_before: int | None,
        expired_before: int | None,
        limit: int | None = None,
        dry_run: bool = False,
    ) -> dict[str, Any]:
        if archived_before is None and expired_before is None:
            raise ApiError.bad_request("必须指定 archivedBefore 或 expiredBefore")
        normalized_limit = min(
            MAX_CLEANUP_LIMIT,
            max(1, limit or self.settings.relay_session_archive_batch_size),
        )
        conditions = []
        if archived_before is not None:
            conditions.append(ARCHIVED_SESSIONS.c.archived_at <= archived_before)
        if expired_before is not None:
            conditions.append(
                ARCHIVED_SESSIONS.c.expires_at.is_not(None)
                & (ARCHIVED_SESSIONS.c.expires_at <= expired_before)
            )
        combined = or_(*conditions)
        with self.database.engine.connect() as conn:
            candidates = (
                conn.execute(
                    select(ARCHIVED_SESSIONS.c.id)
                    .where(combined)
                    .order_by(ARCHIVED_SESSIONS.c.archived_at.asc())
                    .limit(normalized_limit)
                )
                .scalars()
                .all()
            )
        deleted = 0
        skipped_changed = 0
        if not dry_run:
            for session_id in candidates:
                with self.database.engine.begin() as conn:
                    result = conn.execute(
                        delete(ARCHIVED_SESSIONS).where(
                            ARCHIVED_SESSIONS.c.id == session_id,
                            combined,
                        )
                    )
                if result.rowcount == 1:
                    deleted += 1
                else:
                    skipped_changed += 1
        return {
            "matched": len(candidates),
            "deleted": deleted,
            "skippedLocked": 0,
            "skippedChanged": skipped_changed,
            "dryRun": dry_run,
            "limit": normalized_limit,
            "archivedBefore": archived_before,
            "expiredBefore": expired_before,
        }

    def archived_stats(self, now_ms: int | None = None) -> dict[str, Any]:
        now = now_ms if now_ms is not None else utc_now_ms()
        with self.database.engine.connect() as conn:
            active_sessions = int(
                conn.execute(select(func.count()).select_from(SESSIONS)).scalar_one()
            )
            active_expired = int(
                conn.execute(
                    select(func.count())
                    .select_from(SESSIONS)
                    .where(SESSIONS.c.expires_at.is_not(None), SESSIONS.c.expires_at <= now)
                ).scalar_one()
            )
            archived_sessions = int(
                conn.execute(select(func.count()).select_from(ARCHIVED_SESSIONS)).scalar_one()
            )
            archived_expired = int(
                conn.execute(
                    select(func.count())
                    .select_from(ARCHIVED_SESSIONS)
                    .where(
                        ARCHIVED_SESSIONS.c.expires_at.is_not(None),
                        ARCHIVED_SESSIONS.c.expires_at <= now,
                    )
                ).scalar_one()
            )
            archived_messages = int(
                conn.execute(select(func.coalesce(func.sum(ARCHIVED_SESSIONS.c.message_count), 0)))
                .scalar_one()
            )
            archived_oldest = conn.execute(
                select(func.min(ARCHIVED_SESSIONS.c.archived_at))
            ).scalar_one()
            archived_newest = conn.execute(
                select(func.max(ARCHIVED_SESSIONS.c.archived_at))
            ).scalar_one()
            earliest_expiry = conn.execute(
                select(func.min(ARCHIVED_SESSIONS.c.expires_at))
            ).scalar_one()
            latest_expiry = conn.execute(
                select(func.max(ARCHIVED_SESSIONS.c.expires_at))
            ).scalar_one()
        return {
            "activeSessions": active_sessions,
            "activeExpiredSessions": active_expired,
            "archivedSessions": archived_sessions,
            "archivedExpiredSessions": archived_expired,
            "archivedTotalMessages": archived_messages,
            "archivedOldestAt": archived_oldest,
            "archivedNewestAt": archived_newest,
            "archivedEarliestExpiresAt": earliest_expiry,
            "archivedLatestExpiresAt": latest_expiry,
            "archiveAfterDays": self.settings.relay_session_archive_after_days,
            "retentionDays": self.settings.relay_session_retention_days,
        }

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
    def _archived_summary(row: Any) -> dict[str, Any]:
        return {
            "id": row["id"],
            "userId": row["user_id"],
            "apiKeyId": row["api_key_id"],
            "title": row["title"],
            "currentModel": row["current_model"],
            "messageCount": row["message_count"],
            "createdAt": row["created_at"],
            "updatedAt": row["updated_at"],
            "expiresAt": row["expires_at"],
            "archivedAt": row["archived_at"],
        }

    @staticmethod
    def _to_api(row: Any, archived: bool = False) -> dict:
        value = {
            "id": row["id"],
            "userId": row["user_id"],
            "apiKeyId": row["api_key_id"],
            "title": row["title"],
            "currentModel": row["current_model"],
            "status": "archived" if archived else row["status"],
            "messages": SessionService._load_messages(row["messages_json"]),
            "messageCount": row["message_count"],
            "createdAt": row["created_at"],
            "updatedAt": row["updated_at"],
            "expiresAt": row["expires_at"],
        }
        if archived:
            value["archivedAt"] = row["archived_at"]
        return value

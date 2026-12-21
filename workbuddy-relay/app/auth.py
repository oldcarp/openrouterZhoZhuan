from __future__ import annotations

import hashlib
import math
import secrets
import uuid
from dataclasses import dataclass
from typing import Any

import bcrypt
from sqlalchemy import func, select

from .config import Settings
from .db import API_KEYS, USERS, Database, utc_now_ms
from .errors import ApiError

KEY_PREFIX = "ork_"


@dataclass(frozen=True)
class Identity:
    user_id: str
    username: str
    role: str
    api_key_id: str
    api_key_name: str
    rate_limit_rpm: int


class AuthService:
    def __init__(self, database: Database, settings: Settings) -> None:
        self.database = database
        self.settings = settings

    def ensure_static_key(self) -> None:
        token = self.settings.relay_compat_local_token.strip()
        if not token:
            return
        token_hash = self._hash_key(token)
        with self.database.engine.begin() as conn:
            existing = conn.execute(
                select(API_KEYS.c.id).where(API_KEYS.c.key_hash == token_hash)
            ).first()
            if existing:
                return
            username = "local-compat"
            user = conn.execute(
                select(USERS.c.id).where(func.lower(USERS.c.username) == username)
            ).first()
            now = utc_now_ms()
            if user:
                user_id = user[0]
            else:
                user_id = uuid.uuid4().hex
                conn.execute(
                    USERS.insert().values(
                        id=user_id,
                        username=username,
                        email=f"{username}@local.invalid",
                        password_hash=bcrypt.hashpw(
                            secrets.token_hex(16).encode("utf-8"), bcrypt.gensalt()
                        ).decode("utf-8"),
                        role="USER",
                        tenant_id="default",
                        enabled=True,
                        created_at=now,
                    )
                )
            conn.execute(
                API_KEYS.insert().values(
                    id=uuid.uuid4().hex,
                    user_id=user_id,
                    name="本地客户端兼容令牌",
                    prefix=token[:16],
                    key_hash=token_hash,
                    enabled=True,
                    rate_limit_rpm=0,
                    monthly_quota=0,
                    used_quota=0,
                    created_at=now,
                )
            )

    def register(self, username: str, email: str, password: str) -> dict:
        username = username.strip()
        email = email.strip().lower()
        if len(password.encode("utf-8")) > 72:
            raise ApiError.bad_request("password 不能超过 72 字节")
        with self.database.engine.begin() as conn:
            duplicate = conn.execute(
                select(USERS.c.id).where(
                    (func.lower(USERS.c.username) == username.lower())
                    | (func.lower(USERS.c.email) == email.lower())
                )
            ).first()
            if duplicate:
                raise ApiError.conflict("用户名或邮箱已存在")
            user_id = uuid.uuid4().hex
            now = utc_now_ms()
            role = (
                "ADMIN"
                if self.settings.relay_admin_username.strip()
                and username.casefold() == self.settings.relay_admin_username.strip().casefold()
                else "USER"
            )
            conn.execute(
                USERS.insert().values(
                    id=user_id,
                    username=username,
                    email=email,
                    password_hash=bcrypt.hashpw(password.encode("utf-8"), bcrypt.gensalt()).decode(
                        "utf-8"
                    ),
                    role=role,
                    tenant_id="default",
                    enabled=True,
                    created_at=now,
                )
            )
            key_payload = self._issue_key_conn(conn, user_id, "默认密钥", None, 0)
            return {
                "userId": user_id,
                "username": username,
                "apiKeyId": key_payload["apiKeyId"],
                "apiKey": key_payload["apiKey"],
            }

    def login(self, username: str, password: str) -> dict:
        with self.database.engine.begin() as conn:
            row = (
                conn.execute(
                    select(USERS).where(func.lower(USERS.c.username) == username.strip().lower())
                )
                .mappings()
                .first()
            )
            if not row or not row["enabled"]:
                raise ApiError.unauthorized("用户名或密码错误")
            if not bcrypt.checkpw(password.encode("utf-8"), row["password_hash"].encode("utf-8")):
                raise ApiError.unauthorized("用户名或密码错误")
            conn.execute(
                USERS.update().where(USERS.c.id == row["id"]).values(last_login_at=utc_now_ms())
            )
            return {
                "userId": row["id"],
                "username": row["username"],
                "apiKeyId": None,
                "apiKey": None,
            }

    def change_password(self, user_id: str, old_password: str, new_password: str) -> None:
        if len(new_password) < 8:
            raise ApiError.bad_request("新密码长度不能少于 8 位")
        if len(new_password.encode("utf-8")) > 72:
            raise ApiError.bad_request("新密码不能超过 72 字节")
        with self.database.engine.begin() as conn:
            row = (
                conn.execute(
                    select(USERS.c.password_hash, USERS.c.enabled).where(USERS.c.id == user_id)
                )
                .mappings()
                .first()
            )
            if not row or not row["enabled"]:
                raise ApiError.unauthorized("用户不存在或已禁用")
            if not bcrypt.checkpw(
                old_password.encode("utf-8"), row["password_hash"].encode("utf-8")
            ):
                raise ApiError.bad_request("旧密码不正确")
            conn.execute(
                USERS.update()
                .where(USERS.c.id == user_id)
                .values(
                    password_hash=bcrypt.hashpw(
                        new_password.encode("utf-8"), bcrypt.gensalt()
                    ).decode("utf-8")
                )
            )

    def issue_key(
        self,
        user_id: str,
        name: str,
        expires_at: int | None = None,
        rate_limit_rpm: int = 0,
    ) -> dict:
        if expires_at is not None and expires_at <= utc_now_ms():
            raise ApiError.bad_request("API Key 过期时间必须晚于当前时间")
        if rate_limit_rpm < 0 or rate_limit_rpm > 100_000:
            raise ApiError.bad_request("API Key 请求频率限制必须在 0 到 100000 之间")
        with self.database.engine.begin() as conn:
            return self._issue_key_conn(conn, user_id, name, expires_at, rate_limit_rpm)

    def _issue_key_conn(
        self,
        conn,
        user_id: str,
        name: str,
        expires_at: int | None,
        rate_limit_rpm: int,
    ) -> dict:
        raw_key = KEY_PREFIX + secrets.token_hex(24)
        key_id = uuid.uuid4().hex
        now = utc_now_ms()
        conn.execute(
            API_KEYS.insert().values(
                id=key_id,
                user_id=user_id,
                name=name or "默认密钥",
                prefix=raw_key[:16],
                key_hash=self._hash_key(raw_key),
                enabled=True,
                expires_at=expires_at,
                rate_limit_rpm=rate_limit_rpm,
                monthly_quota=0,
                used_quota=0,
                created_at=now,
            )
        )
        return {"apiKeyId": key_id, "apiKey": raw_key}

    def list_keys(self, user_id: str) -> list[dict]:
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(API_KEYS)
                    .where(API_KEYS.c.user_id == user_id)
                    .order_by(API_KEYS.c.created_at.desc())
                )
                .mappings()
                .all()
            )
        return [
            {
                "id": row["id"],
                "name": row["name"],
                "prefix": row["prefix"],
                "enabled": bool(row["enabled"]),
                "expiresAt": row["expires_at"],
                "lastUsedAt": row["last_used_at"],
                "rateLimitRpm": row["rate_limit_rpm"],
                "createdAt": row["created_at"],
            }
            for row in rows
        ]

    def revoke_key(self, user_id: str, key_id: str) -> None:
        with self.database.engine.begin() as conn:
            row = conn.execute(
                select(API_KEYS.c.id).where(API_KEYS.c.id == key_id, API_KEYS.c.user_id == user_id)
            ).first()
            if not row:
                raise ApiError.not_found("API Key 不存在")
            conn.execute(API_KEYS.update().where(API_KEYS.c.id == key_id).values(enabled=False))

    @staticmethod
    def key_summary(row: Any, now_ms: int | None = None) -> dict[str, Any]:
        expires_at = row["expires_at"]
        current = utc_now_ms() if now_ms is None else now_ms
        return {
            "id": row["id"],
            "userId": row["user_id"],
            "prefix": row["prefix"],
            "name": row["name"],
            "enabled": bool(row["enabled"]),
            "expired": expires_at is not None and int(expires_at) <= current,
            "rateLimitRpm": int(row["rate_limit_rpm"] or 0),
            "createdAt": row["created_at"],
            "expiresAt": expires_at,
            "lastUsedAt": row["last_used_at"],
        }

    def list_keys_page(
        self, user_id: str | None = None, page: int = 0, size: int = 20
    ) -> dict[str, Any]:
        normalized_page = max(0, int(page))
        normalized_size = min(100, max(1, int(size)))
        conditions = []
        if isinstance(user_id, str) and user_id.strip():
            conditions.append(API_KEYS.c.user_id == user_id.strip())
        count_query = select(func.count()).select_from(API_KEYS)
        query = select(API_KEYS)
        for condition in conditions:
            count_query = count_query.where(condition)
            query = query.where(condition)
        query = (
            query.order_by(API_KEYS.c.created_at.desc(), API_KEYS.c.id.desc())
            .offset(normalized_page * normalized_size)
            .limit(normalized_size)
        )
        with self.database.engine.connect() as conn:
            total = int(conn.execute(count_query).scalar_one())
            rows = conn.execute(query).mappings().all()
        items = [self.key_summary(dict(row)) for row in rows]
        return {
            "page": normalized_page,
            "size": normalized_size,
            "totalElements": total,
            "totalPages": math.ceil(total / normalized_size) if total else 0,
            "items": items,
        }

    def find_key(self, key_id: str) -> dict[str, Any]:
        with self.database.engine.connect() as conn:
            row = conn.execute(select(API_KEYS).where(API_KEYS.c.id == key_id)).mappings().first()
        if row is None:
            raise ApiError.not_found("API Key 不存在")
        return dict(row)

    def set_key_enabled(self, key_id: str, enabled: bool) -> dict[str, Any]:
        with self.database.engine.begin() as conn:
            result = conn.execute(select(API_KEYS.c.id).where(API_KEYS.c.id == key_id)).first()
            if result is None:
                raise ApiError.not_found("API Key 不存在")
            conn.execute(API_KEYS.update().where(API_KEYS.c.id == key_id).values(enabled=enabled))
        return self.find_key(key_id)

    def update_key_expiry(self, key_id: str, expires_at: int | None) -> dict[str, Any]:
        with self.database.engine.begin() as conn:
            result = conn.execute(select(API_KEYS.c.id).where(API_KEYS.c.id == key_id)).first()
            if result is None:
                raise ApiError.not_found("API Key 不存在")
            conn.execute(
                API_KEYS.update().where(API_KEYS.c.id == key_id).values(expires_at=expires_at)
            )
        return self.find_key(key_id)

    def update_key_rate_limit(self, key_id: str, rate_limit_rpm: Any) -> dict[str, Any]:
        if isinstance(rate_limit_rpm, bool) or rate_limit_rpm is None:
            raise ApiError.bad_request("API Key 请求频率限制必须在 0 到 100000 之间")
        try:
            value = int(rate_limit_rpm)
        except (TypeError, ValueError) as exc:
            raise ApiError.bad_request("API Key 请求频率限制必须在 0 到 100000 之间") from exc
        if value < 0 or value > 100_000:
            raise ApiError.bad_request("API Key 请求频率限制必须在 0 到 100000 之间")
        with self.database.engine.begin() as conn:
            result = conn.execute(select(API_KEYS.c.id).where(API_KEYS.c.id == key_id)).first()
            if result is None:
                raise ApiError.not_found("API Key 不存在")
            conn.execute(
                API_KEYS.update().where(API_KEYS.c.id == key_id).values(rate_limit_rpm=value)
            )
        return self.find_key(key_id)

    def authenticate(self, raw_key: str | None) -> Identity:
        key = self._normalize_key(raw_key)
        if not key:
            raise ApiError.unauthorized("缺少 API Key")
        with self.database.engine.begin() as conn:
            row = (
                conn.execute(
                    select(API_KEYS, USERS)
                    .join(USERS, USERS.c.id == API_KEYS.c.user_id)
                    .where(API_KEYS.c.key_hash == self._hash_key(key))
                )
                .mappings()
                .first()
            )
            if not row:
                raise ApiError.unauthorized("API Key 无效")
            if not row["enabled"]:
                raise ApiError.unauthorized("API Key 已停用")
            now = utc_now_ms()
            if row["expires_at"] is not None and row["expires_at"] <= now:
                raise ApiError.unauthorized("API Key 已过期")
            if not row["enabled_1"]:
                raise ApiError.unauthorized("用户已停用")
            conn.execute(
                API_KEYS.update().where(API_KEYS.c.id == row["id"]).values(last_used_at=now)
            )
            return Identity(
                user_id=row["user_id"],
                username=row["username"],
                role=row["role"],
                api_key_id=row["id"],
                api_key_name=row["name"],
                rate_limit_rpm=row["rate_limit_rpm"] or 0,
            )

    @staticmethod
    def _normalize_key(raw_key: str | None) -> str:
        if not raw_key:
            return ""
        value = raw_key.strip()
        if value.lower().startswith("bearer "):
            value = value[7:].strip()
        return value

    @staticmethod
    def _hash_key(raw_key: str) -> str:
        return hashlib.sha256(raw_key.encode("utf-8")).hexdigest()

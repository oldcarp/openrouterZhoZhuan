from __future__ import annotations

import hashlib
import ipaddress
import threading
import uuid
from typing import Any

from fastapi import Request
from sqlalchemy import delete, func, select, text

from .auth import Identity
from .config import Settings
from .db import RELAY_RATE_LIMIT_EVENTS, Database, utc_now_ms
from .errors import ApiError
from .metrics import RelayMetrics

WINDOW_MS = 60_000


class RateLimiter:
    def __init__(
        self,
        database: Database,
        settings: Settings,
        metrics: RelayMetrics,
        operations: Any | None = None,
    ) -> None:
        self.database = database
        self.settings = settings
        self.metrics = metrics
        self.operations = operations
        self._sqlite_lock = threading.Lock()

    def client_ip(self, request: Request) -> str:
        remote = request.client.host if request.client else "unknown"
        if not self.settings.trust_proxy or not self.settings.trusted_proxy_cidrs.strip():
            return remote
        try:
            remote_ip = ipaddress.ip_address(remote)
        except ValueError:
            return remote
        if not any(remote_ip in network for network in self.settings.trusted_networks()):
            return remote
        networks = self.settings.trusted_networks()
        forwarded = [
            part.strip()
            for part in request.headers.get("x-forwarded-for", "").split(",")
            if part.strip()
        ]
        if not forwarded:
            return remote
        fallback = remote
        # 从右向左跳过可信代理；首个不可信地址才是真实客户端 IP，避免客户端伪造最左值。
        for raw in reversed(forwarded):
            try:
                address = ipaddress.ip_address(raw)
            except ValueError:
                break
            fallback = str(address)
            if not any(address in network for network in networks):
                return str(address)
        return fallback

    def check_public(self, request: Request) -> None:
        self.check_ip(self.client_ip(request))

    def check_authenticated(self, request: Request, identity: Identity) -> None:
        self.check_ip(self.client_ip(request))
        self._check_bucket(
            f"api-key:{identity.api_key_id}",
            identity.rate_limit_rpm,
            "API Key 请求频率超过限制",
        )

    def check_ip(self, ip: str) -> None:
        self._check_bucket(
            "global",
            self.settings.relay_rate_limit_global_rpm,
            "全局请求频率超过限制",
        )
        self._check_bucket(
            f"ip:{ip}",
            self.settings.relay_rate_limit_ip_rpm,
            "出口 IP 请求频率超过限制",
        )

    def _check_bucket(self, raw_key: str, limit: int, message: str) -> None:
        if limit <= 0:
            return
        bucket = hashlib.sha256(raw_key.encode("utf-8")).hexdigest()
        now = utc_now_ms()
        cutoff = now - WINDOW_MS
        if self.database.engine.dialect.name == "postgresql":
            with self.database.engine.begin() as conn:
                # PostgreSQL 跨实例按桶串行化，避免并发下计数-写入竞态导致超限放行
                conn.execute(
                    text("SELECT pg_advisory_xact_lock(hashtext(:bucket))"),
                    {"bucket": bucket},
                )
                self._check_bucket_conn(conn, bucket, limit, message, now, cutoff)
        else:
            with self._sqlite_lock, self.database.engine.begin() as conn:
                self._check_bucket_conn(conn, bucket, limit, message, now, cutoff)

    def _check_bucket_conn(
        self,
        conn,
        bucket: str,
        limit: int,
        message: str,
        now: int,
        cutoff: int,
    ) -> None:
        conn.execute(
            delete(RELAY_RATE_LIMIT_EVENTS).where(
                RELAY_RATE_LIMIT_EVENTS.c.bucket_key == bucket,
                RELAY_RATE_LIMIT_EVENTS.c.event_time <= cutoff,
            )
        )
        count = conn.execute(
            select(func.count())
            .select_from(RELAY_RATE_LIMIT_EVENTS)
            .where(
                RELAY_RATE_LIMIT_EVENTS.c.bucket_key == bucket,
                RELAY_RATE_LIMIT_EVENTS.c.event_time > cutoff,
            )
        ).scalar_one()
        if int(count) >= limit:
            self.metrics.rate_limited.inc()
            if self.operations is not None:
                self.operations.increment("rate_limited")
            raise ApiError.rate_limited(message)
        conn.execute(
            RELAY_RATE_LIMIT_EVENTS.insert().values(
                event_id=uuid.uuid4().hex,
                bucket_key=bucket,
                event_time=now,
            )
        )

from __future__ import annotations

import hashlib
import ipaddress
import uuid

from fastapi import Request
from sqlalchemy import delete, func, select

from .auth import Identity
from .config import Settings
from .db import RELAY_RATE_LIMIT_EVENTS, Database, utc_now_ms
from .errors import ApiError
from .metrics import RelayMetrics

WINDOW_MS = 60_000


class RateLimiter:
    def __init__(self, database: Database, settings: Settings, metrics: RelayMetrics) -> None:
        self.database = database
        self.settings = settings
        self.metrics = metrics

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
        forwarded = request.headers.get("x-forwarded-for", "").split(",")[0].strip()
        if not forwarded:
            return remote
        try:
            return str(ipaddress.ip_address(forwarded))
        except ValueError:
            return remote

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
        with self.database.engine.begin() as conn:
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
                raise ApiError.rate_limited(message)
            conn.execute(
                RELAY_RATE_LIMIT_EVENTS.insert().values(
                    event_id=uuid.uuid4().hex,
                    bucket_key=bucket,
                    event_time=now,
                )
            )

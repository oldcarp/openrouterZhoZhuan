from __future__ import annotations

import asyncio
import contextlib
import hashlib
import logging
import random
import time
import uuid
from dataclasses import dataclass, field
from typing import Any

from sqlalchemy import delete, select, update
from sqlalchemy.exc import IntegrityError

from .db import RELAY_LOCKS, Database
from .errors import ApiError
from .metrics import RelayMetrics

logger = logging.getLogger(__name__)
MAX_LOCK_KEY_LENGTH = 191


@dataclass
class Lease:
    manager: LeaseLockManager = field(repr=False)
    lock_key: str
    owner_id: str
    expires_at: int
    _heartbeat: asyncio.Task[None] | None = field(default=None, repr=False)
    _released: bool = field(default=False, repr=False)

    async def start_heartbeat(self, ttl_ms: int) -> None:
        if self._released or self._heartbeat is not None:
            return
        self._heartbeat = asyncio.create_task(self._heartbeat_loop(max(1, ttl_ms)))

    async def _heartbeat_loop(self, ttl_ms: int) -> None:
        interval = max(0.05, ttl_ms / 3000)
        while not self._released:
            await asyncio.sleep(interval)
            if self._released:
                return
            try:
                renewed = self.manager.renew(self.lock_key, self.owner_id, ttl_ms)
            except Exception:
                logger.exception("lease heartbeat failed lock_key=%s", self.lock_key)
                continue
            if not renewed:
                logger.warning("lease heartbeat lost lock_key=%s", self.lock_key)
                return

    async def aclose(self) -> None:
        if self._released:
            return
        self._released = True
        heartbeat = self._heartbeat
        self._heartbeat = None
        if heartbeat is not None:
            heartbeat.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await heartbeat
        self.manager.release(self.lock_key, self.owner_id)


class LeaseLockManager:
    """Shared database lease locks with optional asynchronous heartbeat renewal."""

    def __init__(self, database: Database, owner_id: str | None = None) -> None:
        self.database = database
        self.owner_id = owner_id or uuid.uuid4().hex

    def try_acquire(self, raw_key: str, ttl_ms: int) -> Lease | None:
        key = self._storage_key(raw_key)
        ttl = max(1, ttl_ms)
        now = int(time.time() * 1000)
        expires_at = now + ttl
        try:
            with self.database.engine.begin() as conn:
                current = conn.execute(
                    select(RELAY_LOCKS.c.expires_at).where(RELAY_LOCKS.c.lock_key == key)
                ).first()
                if current is not None:
                    if int(current[0]) > now:
                        return None
                    result = conn.execute(
                        update(RELAY_LOCKS)
                        .where(
                            RELAY_LOCKS.c.lock_key == key,
                            RELAY_LOCKS.c.expires_at <= now,
                        )
                        .values(owner_id=self.owner_id, expires_at=expires_at)
                    )
                    if result.rowcount != 1:
                        return None
                else:
                    conn.execute(
                        RELAY_LOCKS.insert().values(
                            lock_key=key,
                            owner_id=self.owner_id,
                            expires_at=expires_at,
                        )
                    )
        except IntegrityError:
            return None
        return Lease(
            manager=self,
            lock_key=key,
            owner_id=self.owner_id,
            expires_at=expires_at,
        )

    async def acquire(
        self,
        raw_key: str,
        ttl_ms: int,
        wait_ms: int = 0,
        *,
        heartbeat: bool = True,
    ) -> Lease:
        deadline = asyncio.get_running_loop().time() + max(0, wait_ms) / 1000
        while True:
            lease = self.try_acquire(raw_key, ttl_ms)
            if lease is not None:
                if heartbeat:
                    await lease.start_heartbeat(ttl_ms)
                return lease
            remaining = deadline - asyncio.get_running_loop().time()
            if remaining <= 0:
                raise TimeoutError(f"等待租约超时: {raw_key}")
            await asyncio.sleep(min(0.025, remaining))

    def renew(self, storage_key: str, owner_id: str, ttl_ms: int) -> bool:
        now = int(time.time() * 1000)
        with self.database.engine.begin() as conn:
            result = conn.execute(
                update(RELAY_LOCKS)
                .where(
                    RELAY_LOCKS.c.lock_key == storage_key,
                    RELAY_LOCKS.c.owner_id == owner_id,
                    RELAY_LOCKS.c.expires_at > now,
                )
                .values(expires_at=now + max(1, ttl_ms))
            )
        return result.rowcount == 1

    def release(self, storage_key: str, owner_id: str) -> bool:
        with self.database.engine.begin() as conn:
            result = conn.execute(
                delete(RELAY_LOCKS).where(
                    RELAY_LOCKS.c.lock_key == storage_key,
                    RELAY_LOCKS.c.owner_id == owner_id,
                )
            )
        return result.rowcount == 1

    def purge_expired(self) -> int:
        now = int(time.time() * 1000)
        with self.database.engine.begin() as conn:
            result = conn.execute(delete(RELAY_LOCKS).where(RELAY_LOCKS.c.expires_at <= now))
        return result.rowcount or 0

    @staticmethod
    def _storage_key(raw_key: str) -> str:
        if len(raw_key) <= MAX_LOCK_KEY_LENGTH:
            return raw_key
        digest = hashlib.sha256(raw_key.encode("utf-8")).hexdigest()
        return "sha256:" + digest


class GateLease:
    def __init__(self, lease: Lease, metrics: RelayMetrics) -> None:
        self.lease = lease
        self.metrics = metrics
        self._closed = False

    async def aclose(self) -> None:
        if self._closed:
            return
        self._closed = True
        try:
            await self.lease.aclose()
        finally:
            self.metrics.upstream_queue_active.dec()


class UpstreamRequestGate:
    """Shared upstream concurrency slots backed by relay_locks."""

    def __init__(
        self,
        locks: LeaseLockManager,
        metrics: RelayMetrics,
        max_concurrency: int,
        slot_lease_ms: int,
        wait_ms: int,
        operations: Any | None = None,
    ) -> None:
        self.locks = locks
        self.metrics = metrics
        self.max_concurrency = max(1, max_concurrency)
        self.slot_lease_ms = max(1000, slot_lease_ms)
        self.wait_ms = max(0, wait_ms)
        self.operations = operations

    async def acquire(self) -> GateLease:
        loop = asyncio.get_running_loop()
        deadline = loop.time() + self.wait_ms / 1000
        slot_order = list(range(self.max_concurrency))
        while True:
            random.shuffle(slot_order)
            for slot in slot_order:
                lease = self.locks.try_acquire(
                    f"upstream:slot:{slot}",
                    self.slot_lease_ms,
                )
                if lease is None:
                    continue
                await lease.start_heartbeat(self.slot_lease_ms)
                self.metrics.upstream_queue_active.inc()
                return GateLease(lease, self.metrics)
            remaining = deadline - loop.time()
            if remaining <= 0:
                self.metrics.upstream_queue_rejected.inc()
                if self.operations is not None:
                    self.operations.increment("queue_rejected")
                raise ApiError.unavailable("上游并发队列已满，请稍后重试")
            await asyncio.sleep(min(0.025, remaining))

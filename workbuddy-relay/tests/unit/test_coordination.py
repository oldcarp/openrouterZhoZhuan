from __future__ import annotations

import asyncio

import pytest

from app.coordination import LeaseLockManager, UpstreamRequestGate
from app.db import Database
from app.errors import ApiError
from app.metrics import RelayMetrics


def make_database(tmp_path) -> Database:
    database = Database("sqlite:///" + (tmp_path / "coordination.db").as_posix())
    database.migrate()
    return database


def test_expired_lease_can_be_taken_over(tmp_path) -> None:
    database = make_database(tmp_path)
    first = LeaseLockManager(database, "instance-a")
    second = LeaseLockManager(database, "instance-b")
    try:
        lease = first.try_acquire("job:test", 30)
        assert lease is not None
        assert second.try_acquire("job:test", 1000) is None
        asyncio.run(asyncio.sleep(0.08))
        takeover = second.try_acquire("job:test", 1000)
        assert takeover is not None
        assert first.renew(lease.lock_key, "wrong-owner", 1000) is False
        second.release(takeover.lock_key, takeover.owner_id)
        assert first.purge_expired() >= 0
    finally:
        database.dispose()


@pytest.mark.asyncio
async def test_lease_heartbeat_keeps_lock_until_release(tmp_path) -> None:
    database = make_database(tmp_path)
    first = LeaseLockManager(database, "instance-a")
    second = LeaseLockManager(database, "instance-b")
    try:
        lease = first.try_acquire("job:heartbeat", 180)
        assert lease is not None
        await lease.start_heartbeat(180)
        await asyncio.sleep(0.26)
        assert second.try_acquire("job:heartbeat", 1000) is None
        await lease.aclose()
        takeover = second.try_acquire("job:heartbeat", 1000)
        assert takeover is not None
        second.release(takeover.lock_key, takeover.owner_id)
    finally:
        database.dispose()


@pytest.mark.asyncio
async def test_shared_upstream_gate_rejects_when_all_slots_busy(tmp_path) -> None:
    database = make_database(tmp_path)
    metrics = RelayMetrics()
    first_locks = LeaseLockManager(database, "instance-a")
    second_locks = LeaseLockManager(database, "instance-b")
    first_gate = UpstreamRequestGate(first_locks, metrics, 1, 5000, 0)
    second_gate = UpstreamRequestGate(second_locks, metrics, 1, 5000, 0)
    try:
        held = await first_gate.acquire()
        with pytest.raises(ApiError) as raised:
            await second_gate.acquire()
        assert raised.value.status_code == 503
        assert metrics.upstream_queue_active._value.get() == 1
        assert metrics.upstream_queue_rejected._value.get() == 1

        await held.aclose()
        assert metrics.upstream_queue_active._value.get() == 0
        next_lease = await second_gate.acquire()
        assert metrics.upstream_queue_active._value.get() == 1
        await next_lease.aclose()
        assert metrics.upstream_queue_active._value.get() == 0
    finally:
        database.dispose()

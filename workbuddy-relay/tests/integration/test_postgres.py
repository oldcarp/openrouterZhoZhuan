from __future__ import annotations

import asyncio
import os
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor

import pytest
from sqlalchemy import create_engine, inspect, select, text
from sqlalchemy.engine import make_url

from app.config import Settings
from app.coordination import LeaseLockManager, UpstreamRequestGate
from app.db import RELAY_LOCKS, SCHEMA_MIGRATIONS, Database
from app.errors import ApiError
from app.metrics import RelayMetrics
from app.quota import QuotaService
from app.rate_limit import RateLimiter

PG_ADMIN_URL = os.environ.get("TEST_DATABASE_URL", "").strip()
pytestmark = pytest.mark.skipif(not PG_ADMIN_URL, reason="TEST_DATABASE_URL not configured")


def _create_temp_database() -> tuple[str, str, object]:
    admin_url = make_url(PG_ADMIN_URL)
    name = f"wb_relay_test_{uuid.uuid4().hex[:10]}"
    admin_engine = create_engine(admin_url, isolation_level="AUTOCOMMIT")
    with admin_engine.connect() as conn:
        conn.execute(text(f'CREATE DATABASE "{name}"'))
    temp_url = admin_url.set(database=name).render_as_string(hide_password=False)
    return name, temp_url, admin_engine


def _drop_temp_database(name: str, admin_engine) -> None:
    with admin_engine.connect() as conn:
        conn.execute(text(f'DROP DATABASE IF EXISTS "{name}" WITH (FORCE)'))
    admin_engine.dispose()


@pytest.fixture
def pg_database():
    name, url, admin_engine = _create_temp_database()
    try:
        yield url
    finally:
        _drop_temp_database(name, admin_engine)


def test_concurrent_migrations_are_serialized(pg_database: str) -> None:
    errors: list[Exception] = []
    barrier = threading.Barrier(2)

    def run() -> None:
        database = Database(pg_database)
        try:
            barrier.wait(timeout=10)
            database.migrate()
        except Exception as exc:  # pragma: no cover - collected for assertion
            errors.append(exc)
        finally:
            database.dispose()

    threads = [threading.Thread(target=run) for _ in range(2)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=30)
    assert errors == []

    database = Database(pg_database)
    try:
        with database.engine.connect() as conn:
            versions = [row[0] for row in conn.execute(select(SCHEMA_MIGRATIONS.c.version))]
        assert versions == [
            "0001_initial",
            "0002_wp1_indexes",
            "0003_wp1_health_probe_timestamp",
            "0004_wp1_operations_metrics",
            "0005_wp3_policies_scheduling",
            "0006_wp4_governance",
            "0007_wp5_calibration",
        ]
        tables = set(inspect(database.engine).get_table_names())
        assert {
            "users",
            "api_keys",
            "sessions",
            "archived_sessions",
            "relay_locks",
            "management_audit",
        }.issubset(tables)
    finally:
        database.dispose()


def test_lease_takeover_and_shared_gate_across_two_instances(pg_database: str) -> None:
    setup = Database(pg_database)
    setup.migrate()
    setup.dispose()
    instance_a = Database(pg_database)
    instance_b = Database(pg_database)
    try:
        manager_a = LeaseLockManager(instance_a, owner_id="instance-a")
        manager_b = LeaseLockManager(instance_b, owner_id="instance-b")
        lease = manager_a.try_acquire("job:model-refresh", 300)
        assert lease is not None
        assert manager_b.try_acquire("job:model-refresh", 300) is None
        time.sleep(0.45)
        taken = manager_b.try_acquire("job:model-refresh", 300)
        assert taken is not None
        assert manager_a.renew(taken.lock_key, "instance-a", 300) is False
        manager_b.release(taken.lock_key, taken.owner_id)

        async def exercise_gate() -> None:
            gate_a = UpstreamRequestGate(
                manager_a, RelayMetrics(), max_concurrency=2, slot_lease_ms=5_000, wait_ms=30
            )
            gate_b = UpstreamRequestGate(
                manager_b, RelayMetrics(), max_concurrency=2, slot_lease_ms=5_000, wait_ms=30
            )
            first = await gate_a.acquire()
            second = await gate_b.acquire()
            with pytest.raises(ApiError) as raised:
                await gate_a.acquire()
            assert raised.value.status_code == 503
            await first.aclose()
            third = await gate_b.acquire()
            await second.aclose()
            await third.aclose()

        asyncio.run(exercise_gate())
        with instance_a.engine.connect() as conn:
            leftover = conn.execute(
                select(RELAY_LOCKS.c.lock_key).where(RELAY_LOCKS.c.lock_key.like("upstream:slot:%"))
            ).all()
        assert leftover == []
    finally:
        instance_a.dispose()
        instance_b.dispose()


def test_concurrent_quota_records_are_not_lost(pg_database: str) -> None:
    database = Database(pg_database)
    database.migrate()
    settings = Settings(
        runtime_mode="test",
        data_dir=".",
        relay_quota_default_daily_token_limit=1_000_000,
    )
    quota = QuotaService(database, settings)
    try:
        with ThreadPoolExecutor(max_workers=6) as pool:
            list(
                pool.map(
                    lambda _: quota.record("concurrent-key", "model-x", 3),
                    range(60),
                )
            )
        assert quota.used_total("concurrent-key") == 180
        assert quota.request_count("concurrent-key") == 60
    finally:
        database.dispose()


def test_rate_limit_check_is_atomic_under_concurrency(pg_database: str) -> None:
    database = Database(pg_database)
    database.migrate()
    settings = Settings(
        runtime_mode="test",
        data_dir=".",
        relay_rate_limit_ip_rpm=5,
        relay_rate_limit_global_rpm=0,
    )
    limiter = RateLimiter(database, settings, RelayMetrics())

    def attempt(_: int) -> bool:
        try:
            limiter.check_ip("203.0.113.50")
            return True
        except ApiError:
            return False

    try:
        with ThreadPoolExecutor(max_workers=10) as pool:
            results = list(pool.map(attempt, range(20)))
        assert sum(results) == 5
    finally:
        database.dispose()

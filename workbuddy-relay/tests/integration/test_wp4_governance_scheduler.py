from __future__ import annotations

import time
from pathlib import Path

from sqlalchemy import delete, func, select, text

from app.db import GOVERNANCE_REPORT_SNAPSHOTS, MANAGEMENT_AUDIT, OPERATIONAL_EVENTS
from tests.conftest import FakeProvider, auth_headers, register_user


def _seed_old_audit(services, count: int = 2) -> None:
    now_ms = int(time.time() * 1000)
    old_ms = now_ms - 30 * 86_400_000
    with services.database.engine.begin() as conn:
        for index in range(count):
            conn.execute(
                MANAGEMENT_AUDIT.insert().values(
                    created_at=old_ms,
                    actor_user_id="legacy-old",
                    actor_api_key_id=None,
                    action="old.action",
                    target_type="LEGACY",
                    target_id=f"old-{index}",
                    detail_json="{}",
                )
            )
        conn.execute(
            MANAGEMENT_AUDIT.insert().values(
                created_at=now_ms,
                actor_user_id="recent",
                actor_api_key_id=None,
                action="recent.action",
                target_type="RECENT",
                target_id="recent-1",
                detail_json="{}",
            )
        )


def _events(services, event_type: str) -> list[dict]:
    with services.database.engine.connect() as conn:
        rows = (
            conn.execute(
                select(OPERATIONAL_EVENTS)
                .where(OPERATIONAL_EVENTS.c.event_type == event_type)
                .order_by(OPERATIONAL_EVENTS.c.id)
            )
            .mappings()
            .all()
        )
    return [dict(row) for row in rows]


def test_governance_cleanup_and_snapshot_scheduler(client_factory, monkeypatch) -> None:
    client, _, _ = client_factory(
        relay_governance_audit_retention_days=7,
        relay_governance_snapshot_enabled=True,
        relay_governance_verification_enabled=False,
    )
    admin = register_user(client, "admin")
    services = client.app.state.services
    scheduler = services.governance_scheduler
    _seed_old_audit(services, count=2)

    lease = services.locks.try_acquire("data-governance-cleanup", 60_000)
    assert lease is not None
    assert scheduler.run_scheduled_cleanup() is None
    services.locks.release(lease.lock_key, lease.owner_id)

    cleanup = scheduler.run_scheduled_cleanup()
    assert cleanup is not None
    assert cleanup["dryRun"] is False
    datasets = {item["dataset"]: item for item in cleanup["datasets"]}
    assert len(datasets) == 10
    assert datasets["audit"]["deletedRows"] == 2
    assert datasets["audit"]["status"] == "completed"
    with services.database.engine.connect() as conn:
        remaining = conn.execute(text("SELECT COUNT(*) FROM management_audit")).scalar()
    assert remaining == 1

    services.settings.relay_governance_enabled = False
    assert scheduler.run_scheduled_cleanup() is None
    services.settings.relay_governance_enabled = True

    original_cleanup = services.governance._execute_cleanup

    def broken_cleanup(dry_run: bool):
        raise RuntimeError("cleanup boom")

    monkeypatch.setattr(services.governance, "_execute_cleanup", broken_cleanup)
    assert scheduler.run_scheduled_cleanup() is None
    failed_events = _events(services, "gov_cleanup_schedule_failed")
    assert len(failed_events) == 1
    assert failed_events[0]["status"] == "failed"
    assert "cleanup boom" in failed_events[0]["details_json"]
    monkeypatch.setattr(services.governance, "_execute_cleanup", original_cleanup)

    # 快照：锁占用时跳过，正常生成 SCHEDULED 快照并写自动审计
    snapshot_lease = services.locks.try_acquire("governance-report-snapshot", 60_000)
    assert snapshot_lease is not None
    assert scheduler.run_scheduled_snapshot() is None
    services.locks.release(snapshot_lease.lock_key, snapshot_lease.owner_id)

    snapshot = scheduler.run_scheduled_snapshot()
    assert snapshot is not None
    assert snapshot["triggerType"] == "SCHEDULED"
    assert snapshot["archiveStatus"] == "ARCHIVED"
    assert snapshot["archiveTarget"] == "LOCAL"
    archived_path = Path(snapshot["archiveLocation"])
    assert archived_path.is_file()
    payload = services.snapshots.snapshot_payload(snapshot["id"])
    assert payload["trendReport"]["capacityForecast"] is not None
    assert payload["hourlyCapacity"] is not None
    audit_page = services.audit.search(action="governance.snapshot.auto_create", page=0, size=10)
    assert audit_page["totalElements"] == 1
    audit_item = audit_page["items"][0]
    assert audit_item["targetType"] == "GOVERNANCE_SNAPSHOT"
    assert audit_item["targetId"] == snapshot["id"]
    assert audit_item["details"]["triggerType"] == "SCHEDULED"
    assert audit_item["details"]["archiveStatus"] == "ARCHIVED"
    assert audit_item["details"]["payloadHash"] == snapshot["payloadHash"]

    services.settings.relay_governance_snapshot_enabled = False
    assert scheduler.run_scheduled_snapshot() is None
    services.settings.relay_governance_snapshot_enabled = True

    original_archive = services.snapshots._archive_payload
    monkeypatch.setattr(
        services.snapshots,
        "_archive_payload",
        lambda snapshot_arg, payload_json: {
            "status": "FAILED",
            "target": "LOCAL",
            "location": None,
            "objectKey": None,
            "bucket": None,
            "error": "disk full",
        },
    )
    degraded_snapshot = scheduler.run_scheduled_snapshot()
    assert degraded_snapshot is not None
    assert degraded_snapshot["archiveStatus"] == "FAILED"
    degraded_events = _events(services, "gov_snapshot_archive_failed")
    assert len(degraded_events) == 1
    assert degraded_events[0]["status"] == "degraded"
    assert "disk full" in degraded_events[0]["details_json"]
    monkeypatch.setattr(services.snapshots, "_archive_payload", original_archive)

    original_create = services.snapshots.create_snapshot

    def broken_snapshot(trigger_type: str = "MANUAL"):
        raise RuntimeError("snap boom")

    monkeypatch.setattr(services.snapshots, "create_snapshot", broken_snapshot)
    assert scheduler.run_scheduled_snapshot() is None
    create_events = _events(services, "gov_snapshot_create_failed")
    assert len(create_events) == 1
    assert create_events[0]["status"] == "failed"
    assert "snap boom" in create_events[0]["details_json"]
    monkeypatch.setattr(services.snapshots, "create_snapshot", original_create)

    # 权限与列表（确认调度生成物可被管理员 API 查看）
    headers = auth_headers(admin)
    listed = client.get("/v1/admin/governance/snapshots", headers=headers).json()
    assert len(listed) == 2
    assert {item["triggerType"] for item in listed} == {"SCHEDULED"}


def test_governance_archive_verification_scheduler(client_factory, monkeypatch) -> None:
    client, _, _ = client_factory(
        relay_governance_verification_enabled=True,
        relay_governance_verification_batch_size=2,
        relay_governance_restore_verification_enabled=True,
        relay_governance_snapshot_enabled=False,
    )
    register_user(client, "admin")
    services = client.app.state.services
    scheduler = services.governance_scheduler
    snapshots = [services.snapshots.create_snapshot("MANUAL") for _ in range(3)]
    objects = services.snapshots.list_objects(limit=100)
    assert len(objects) == 3
    target_object = next(item for item in objects if item["snapshotId"] == snapshots[2]["id"])

    lease = services.locks.try_acquire("governance-archive-verification", 60_000)
    assert lease is not None
    assert scheduler.run_scheduled_archive_verification() is None
    services.locks.release(lease.lock_key, lease.owner_id)

    first = scheduler.run_scheduled_archive_verification()
    assert first is not None and len(first) == 2
    assert all(item["status"] == "VERIFIED" for item in first)
    assert all(item["restoreRequested"] and item["restoreVerified"] for item in first)
    audits = services.audit.search(
        action="governance.archive_objects.verify_batch", page=0, size=10
    )
    assert audits["totalElements"] == 1
    assert audits["items"][0]["details"]["processed"] == 2
    assert audits["items"][0]["details"]["healthy"] == 2
    assert audits["items"][0]["details"]["failed"] == 0
    assert audits["items"][0]["details"]["restoreHealthy"] == 2
    assert _events(services, "gov_archive_verify_failed") == []

    # 破坏未校验对象的归档文件，第二轮批量校验应产出 MISSING 与降级事件
    Path(target_object["location"]).unlink()
    second = scheduler.run_scheduled_archive_verification()
    assert second is not None and len(second) == 2
    by_object = {item["objectId"]: item for item in second}
    assert by_object[target_object["id"]]["status"] == "MISSING"
    degraded = _events(services, "gov_archive_verify_failed")
    assert len(degraded) == 1
    assert degraded[0]["status"] == "degraded"
    assert "failed=1" in degraded[0]["details_json"]
    audits = services.audit.search(
        action="governance.archive_objects.verify_batch", page=0, size=10
    )
    assert audits["totalElements"] == 2
    assert audits["items"][0]["details"]["failed"] == 1

    services.settings.relay_governance_verification_enabled = False
    assert scheduler.run_scheduled_archive_verification() is None
    services.settings.relay_governance_verification_enabled = True

    original_verify_batch = services.snapshots.verify_batch

    def broken_verify(limit=None, restore=None):
        raise RuntimeError("verify boom")

    monkeypatch.setattr(services.snapshots, "verify_batch", broken_verify)
    assert scheduler.run_scheduled_archive_verification() is None
    job_events = _events(services, "gov_archive_verify_job_failed")
    assert len(job_events) == 1
    assert job_events[0]["status"] == "failed"
    assert "verify boom" in job_events[0]["details_json"]
    monkeypatch.setattr(services.snapshots, "verify_batch", original_verify_batch)

    # 无对象的正常空批次返回空列表且不产生审计
    with services.database.engine.begin() as conn:
        conn.execute(delete(GOVERNANCE_REPORT_SNAPSHOTS))
        conn.execute(text("DELETE FROM governance_archive_objects"))
    assert scheduler.run_scheduled_archive_verification() == []


def test_governance_scheduler_runs_in_app_lifespan(client_factory) -> None:
    client, _, _ = client_factory(
        FakeProvider(),
        relay_background_tasks_enabled=True,
        relay_governance_initial_delay_seconds=0,
        relay_governance_cleanup_interval_seconds=3600,
        relay_governance_snapshot_initial_delay_seconds=0,
        relay_governance_snapshot_interval_seconds=3600,
        relay_governance_verification_initial_delay_seconds=1,
        relay_governance_verification_interval_seconds=3600,
        relay_governance_verification_enabled=True,
        relay_calibration_experiment_enabled=False,
        relay_alert_enabled=False,
        relay_session_cleanup_enabled=False,
    )
    services = client.app.state.services
    deadline = time.time() + 6.0
    snapshot_count = 0
    audit_total = 0
    while time.time() < deadline:
        with services.database.engine.connect() as conn:
            snapshot_count = int(
                conn.execute(select(func.count()).select_from(GOVERNANCE_REPORT_SNAPSHOTS)).scalar()
                or 0
            )
        audit_total = services.audit.search(
            action="governance.snapshot.auto_create", page=0, size=5
        )["totalElements"]
        verify_total = services.audit.search(
            action="governance.archive_objects.verify_batch", page=0, size=5
        )["totalElements"]
        if snapshot_count >= 1 and audit_total >= 1 and verify_total >= 1:
            break
        time.sleep(0.15)
    assert snapshot_count >= 1
    assert audit_total >= 1
    assert verify_total >= 1
    with services.database.engine.connect() as conn:
        triggers = {
            row[0] for row in conn.execute(select(GOVERNANCE_REPORT_SNAPSHOTS.c.trigger_type)).all()
        }
    assert triggers == {"SCHEDULED"}

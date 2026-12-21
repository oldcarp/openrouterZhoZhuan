from __future__ import annotations

import hashlib
import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from app.db import (
    MANAGEMENT_AUDIT,
    MODEL_SWITCHES,
    MODEL_TRAFFIC_DAILY,
)
from tests.conftest import auth_headers, register_user, upstream_response


def _seed_old_audit(client, count: int = 3) -> None:
    services = client.app.state.services
    old_ts = int(time.time() * 1000) - 30 * 86400 * 1000
    recent_ts = int(time.time() * 1000)
    with services.database.engine.begin() as conn:
        for index in range(count):
            conn.execute(
                MANAGEMENT_AUDIT.insert().values(
                    created_at=old_ts,
                    actor_user_id="legacy-user",
                    actor_api_key_id=None,
                    action="legacy.old",
                    target_type="LEGACY",
                    target_id=f"old-{index}",
                    detail_json="{}",
                )
            )
        conn.execute(
            MANAGEMENT_AUDIT.insert().values(
                created_at=recent_ts,
                actor_user_id="legacy-user",
                actor_api_key_id=None,
                action="legacy.recent",
                target_type="LEGACY",
                target_id="recent",
                detail_json="{}",
            )
        )


def test_governance_report_cleanup_dryrun_and_batches(client_factory) -> None:
    client, _, _ = client_factory(
        relay_governance_audit_retention_days=7,
        relay_governance_switch_retention_days=0,
        relay_governance_batch_size=2,
        relay_governance_max_batches=1,
    )
    admin = register_user(client, "admin")
    normal = register_user(client, "normal-user")
    headers = auth_headers(admin)
    _seed_old_audit(client, count=3)

    assert client.get("/v1/admin/governance/report").status_code == 401
    assert (
        client.get("/v1/admin/governance/report", headers=auth_headers(normal)).status_code == 403
    )

    report = client.get("/v1/admin/governance/report", headers=headers)
    assert report.status_code == 200, report.text
    body = report.json()
    assert len(body["datasets"]) == 10
    names = [item["dataset"] for item in body["datasets"]]
    assert names == [
        "audit", "switch", "traffic", "traffic_breakdown", "traffic_hourly",
        "quota", "operations_event", "operations_metrics", "archived_session",
        "governance_snapshot",
    ]
    dataset_map = {item["dataset"]: item for item in body["datasets"]}
    audit = dataset_map["audit"]
    assert audit["tableName"] == "management_audit"
    assert audit["retentionDays"] == 7
    assert audit["totalRows"] == 4
    assert audit["eligibleRows"] == 3
    assert audit["status"] == "active"
    assert audit["cutoff"] and audit["oldestValue"] and audit["newestValue"]
    switch = dataset_map["switch"]
    assert switch["retentionDays"] == 0
    assert switch["eligibleRows"] == 0
    assert switch["status"] == "disabled"
    assert switch["cutoff"] is None
    assert "generatedAt" in body
    assert "auditByAction" in body and "switchesByReason" in body
    assert "trafficByModel" in body and "archivedByModel" in body

    dry = client.post("/v1/admin/governance/cleanup", headers=headers)
    assert dry.status_code == 200, dry.text
    dry_body = dry.json()
    assert dry_body["dryRun"] is True
    dry_map = {item["dataset"]: item for item in dry_body["datasets"]}
    assert dry_map["audit"]["eligibleRows"] == 3
    assert dry_map["audit"]["deletedRows"] == 0
    assert dry_map["audit"]["status"] == "dry_run"
    assert dry_map["switch"]["status"] == "disabled"

    first = client.post("/v1/admin/governance/cleanup?dryRun=false", headers=headers).json()
    assert first["dryRun"] is False
    first_audit = {item["dataset"]: item for item in first["datasets"]}["audit"]
    assert first_audit["eligibleRows"] == 3
    assert first_audit["deletedRows"] == 2
    assert first_audit["batches"] == 1
    assert first_audit["truncated"] is True
    assert first_audit["status"] == "truncated"

    second = client.post("/v1/admin/governance/cleanup?dryRun=false", headers=headers).json()
    second_audit = {item["dataset"]: item for item in second["datasets"]}["audit"]
    assert second_audit["eligibleRows"] == 1
    assert second_audit["deletedRows"] == 1
    assert second_audit["truncated"] is False
    assert second_audit["status"] == "completed"

    report_after = client.get("/v1/admin/governance/report", headers=headers).json()
    after_map = {item["dataset"]: item for item in report_after["datasets"]}
    assert after_map["audit"]["totalRows"] < audit["totalRows"]

    cleanup_audit = client.get(
        "/v1/admin/audit?action=governance.cleanup&size=10", headers=headers
    ).json()
    assert cleanup_audit["totalElements"] == 2


def test_governance_trends_and_export(client_factory) -> None:
    client, _, _ = client_factory()
    admin = register_user(client, "admin")
    headers = auth_headers(admin)
    providers = client.app.state.services.provider
    providers.chat_queue.append(upstream_response(content="ok"))
    assert client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hi"}]},
    ).status_code == 200
    # flush operational metrics to daily table
    assert client.get("/v1/admin/operations/metrics?days=1", headers=headers).status_code == 200

    now_ms = int(time.time() * 1000)
    today = client.app.state.services.governance._now_local().date().isoformat()
    with client.app.state.services.database.engine.begin() as conn:
        conn.execute(
            MODEL_SWITCHES.insert().values(
                switch_time=now_ms,
                session_id="sess-1",
                from_model="glm-5.3",
                to_model="glm-latest",
                reason="rate_limited",
                status="success",
                user_id="u1",
                api_key_id="k1",
                upstream_status=429,
                error_type="rate_limited",
                error_message="limited",
                backoff_millis=0,
                retry_count=1,
            )
        )
        conn.execute(
            MODEL_TRAFFIC_DAILY.insert().values(
                id="traffic-1", model_id="m1", date=today, attempts=5, successes=4,
                failures=1, rate_limited=0, region_blocked=0, timeouts=0,
                total_latency_millis=500, max_latency_millis=200, last_updated_at=now_ms,
            )
        )
    event = client.post(
        "/v1/admin/operations/events",
        headers=headers,
        json={"eventType": "trend.check", "status": "failed"},
    )
    assert event.status_code == 200

    trends = client.get("/v1/admin/governance/trends?days=7", headers=headers)
    assert trends.status_code == 200, trends.text
    trend_body = trends.json()
    assert trend_body["days"] == 7
    assert len(trend_body["currentPeriod"]) == 7
    assert len(trend_body["previousPeriod"]) == 7
    assert trend_body["currentPeriod"][-1]["date"] == today
    comparisons = {item["metric"]: item for item in trend_body["comparisons"]}
    assert comparisons["switchCount"]["currentTotal"] >= 1
    assert comparisons["trafficAttempts"]["currentTotal"] >= 5
    assert comparisons["trafficFailures"]["currentTotal"] >= 1
    assert comparisons["eventTotal"]["currentTotal"] >= 1
    assert comparisons["eventTotal"]["direction"] in ("up", "down", "flat")
    assert len(trend_body["retentionRecommendations"]) == 10
    forecast = trend_body["capacityForecast"]
    assert forecast is not None
    assert forecast["historyDays"] == 7 and forecast["horizonDays"] == 7
    assert len(forecast["dailyForecast"]) == 7
    assert client.get("/v1/admin/governance/trends?days=0", headers=headers).status_code == 400

    csv_export = client.get(
        "/v1/admin/governance/export?dataset=switch&format=csv", headers=headers
    )
    assert csv_export.status_code == 200, csv_export.text
    assert csv_export.headers["content-type"].startswith("text/csv")
    assert "attachment" in csv_export.headers["content-disposition"]
    csv_lines = csv_export.text.strip().splitlines()
    assert csv_lines[0].startswith("id,switch_time,session_id,from_model,to_model")
    assert "glm-5.3,glm-latest,rate_limited,success" in csv_lines[1]

    jsonl_export = client.get(
        "/v1/admin/governance/export?dataset=audit&format=jsonl", headers=headers
    )
    assert jsonl_export.status_code == 200
    assert jsonl_export.headers["content-type"].startswith("application/x-ndjson")
    lines = [json.loads(line) for line in jsonl_export.text.strip().splitlines()]
    assert len(lines) >= 1
    assert {"id", "action", "target_type", "created_at"} <= set(lines[0])

    limited = client.get(
        "/v1/admin/governance/export?dataset=audit&format=jsonl&limit=1", headers=headers
    )
    assert len([line for line in limited.text.strip().splitlines() if line]) == 1

    traffic_export = client.get(
        "/v1/admin/governance/export?dataset=traffic&format=csv", headers=headers
    )
    assert "m1" in traffic_export.text

    for bad in (
        "dataset=unknown",
        "dataset=audit&format=xml",
        "dataset=audit&limit=100001",
        "dataset=audit&from=not-a-date",
        "dataset=audit&from=2026-12-10&to=2026-12-01",
    ):
        assert client.get(
            f"/v1/admin/governance/export?{bad}", headers=headers
        ).status_code == 400, bad

    audit = client.get(
        "/v1/admin/audit?action=governance.export&size=20", headers=headers
    ).json()
    assert audit["totalElements"] >= 3


def test_snapshot_diff_visualize_download_and_local_archive(client_factory, tmp_path) -> None:
    archive_dir = tmp_path / "gov-archive"
    client, _, _ = client_factory(
        relay_governance_archive_mode="local",
        relay_governance_archive_local_directory=str(archive_dir),
        relay_governance_lifecycle_retention_days=30,
    )
    admin = register_user(client, "admin")
    normal = register_user(client, "normal-user")
    headers = auth_headers(admin)

    assert client.get("/v1/admin/governance/snapshots").status_code == 401
    assert (
        client.get(
            "/v1/admin/governance/snapshots", headers=auth_headers(normal)
        ).status_code == 403
    )

    created = client.post("/v1/admin/governance/snapshots", headers=headers)
    assert created.status_code == 200, created.text
    snapshot = created.json()
    snapshot_id = snapshot["id"]
    assert snapshot["triggerType"] == "MANUAL"
    assert snapshot["windowDays"] == 14
    assert snapshot["horizonDays"] == 7
    assert snapshot["hourlyDays"] == 7
    assert snapshot["hourlyHorizonHours"] == 24
    assert snapshot["datasetCount"] == 10
    assert snapshot["totalRows"] >= 0 and snapshot["eligibleRows"] >= 0
    assert snapshot["archiveStatus"] == "ARCHIVED"
    assert snapshot["archiveTarget"] == "LOCAL"
    assert snapshot["archiveError"] is None
    assert len(snapshot["payloadHash"]) == 64
    assert snapshot["payloadSizeBytes"] > 0
    assert "payload" not in snapshot

    archived_path = Path(snapshot["archiveLocation"])
    assert archived_path.is_file()
    archived_bytes = archived_path.read_bytes()
    assert hashlib.sha256(archived_bytes).hexdigest() == snapshot["payloadHash"]
    assert len(archived_bytes) == snapshot["payloadSizeBytes"]
    payload = json.loads(archived_bytes.decode("utf-8"))
    assert len(payload["governanceReport"]["datasets"]) == 10
    assert "trendReport" in payload
    hourly_capacity = payload["hourlyCapacity"]
    assert hourly_capacity is not None
    assert hourly_capacity["historyDays"] == 7 and hourly_capacity["horizonHours"] == 24
    assert len(hourly_capacity["hourlyForecast"]) == 24

    listed = client.get("/v1/admin/governance/snapshots", headers=headers).json()
    assert len(listed) == 1 and listed[0]["id"] == snapshot_id
    detail = client.get(f"/v1/admin/governance/snapshots/{snapshot_id}", headers=headers).json()
    assert detail["payload"]["governanceReport"]["datasets"][0]["dataset"] == "audit"
    assert (
        client.get("/v1/admin/governance/snapshots/missing", headers=headers).status_code == 404
    )

    downloaded = client.get(
        f"/v1/admin/governance/snapshots/{snapshot_id}/download", headers=headers
    )
    assert downloaded.status_code == 200
    assert downloaded.headers["content-type"].startswith("application/json")
    assert (
        f'filename="governance-snapshot-{snapshot_id}.json"'
        in downloaded.headers["content-disposition"]
    )
    assert downloaded.content == archived_bytes

    visual = client.get(
        f"/v1/admin/governance/snapshots/{snapshot_id}/visualize", headers=headers
    )
    assert visual.status_code == 200
    assert visual.headers["content-type"].startswith("text/html")
    assert "default-src 'none'" in visual.headers["content-security-policy"]
    assert visual.headers["x-content-type-options"] == "nosniff"
    assert f"Governance Snapshot {snapshot_id}" in visual.text
    assert "<td>management_audit</td>" in visual.text

    # 新增一条运维事件后生成第二份快照，验证 diff 字段
    client.post(
        "/v1/admin/operations/events",
        headers=headers,
        json={"eventType": "snapshot.diff", "status": "success"},
    )
    second = client.post("/v1/admin/governance/snapshots", headers=headers).json()
    assert second["id"] != snapshot_id
    diff = client.get(
        "/v1/admin/governance/snapshots/diff",
        headers=headers,
        params={"from": snapshot_id, "to": second["id"]},
    )
    assert diff.status_code == 200, diff.text
    diff_body = diff.json()
    assert diff_body["fromSnapshotId"] == snapshot_id
    assert diff_body["toSnapshotId"] == second["id"]
    assert diff_body["datasetCountDelta"] == 0
    assert diff_body["totalRowsDelta"] >= 1
    assert "eligibleRowsDelta" in diff_body
    assert "trafficAttemptsDelta" in diff_body and "trafficTokensDelta" in diff_body
    assert diff_body["hourlyAttemptsDelta"] == 0
    assert len(diff_body["datasets"]) == 10
    operations_event_delta = [
        item for item in diff_body["datasets"] if item["dataset"] == "operations_event"
    ][0]
    assert operations_event_delta["totalRowsDelta"] == 1

    # 归档对象：列表 / 详情 / 统计 / 生命周期策略
    objects = client.get("/v1/admin/governance/archive-objects", headers=headers).json()
    assert len(objects) == 2
    target_obj = [item for item in objects if item["snapshotId"] == snapshot_id][0]
    assert target_obj["target"] == "LOCAL"
    assert target_obj["verificationStatus"] == "UNVERIFIED"
    assert target_obj["restoreStatus"] == "UNVERIFIED"
    assert target_obj["lifecycleState"] == "ACTIVE"
    assert target_obj["lifecycleRetentionDays"] == 30
    assert target_obj["lifecyclePolicy"] == "local-retain-30d"
    assert target_obj["lifecycleExpiresAt"]

    stats = client.get("/v1/admin/governance/archive-objects/stats", headers=headers).json()
    assert stats["totalObjects"] == 2
    assert stats["totalSizeBytes"] == snapshot["payloadSizeBytes"] + second["payloadSizeBytes"]
    assert stats["byTarget"] == {"LOCAL": 2}
    assert stats["byVerificationStatus"] == {"UNVERIFIED": 2}
    assert stats["byLifecycleState"] == {"ACTIVE": 2}
    assert stats["failedVerificationObjects"] == 0
    assert stats["dueLifecycleObjects"] == 0

    policy = client.get(
        "/v1/admin/governance/archive-objects/lifecycle-policy", headers=headers
    ).json()
    assert policy["archiveMode"] == "local"
    assert policy["retentionDays"] == 30
    assert policy["s3LifecycleEnabled"] is False
    assert policy["s3LifecycleRule"]["status"] == "Disabled"
    assert policy["s3LifecycleRule"]["expirationDays"] == 30
    assert policy["activeObjects"] == 2 and policy["dueObjects"] == 0

    # verify / restore-verify
    verified = client.post(
        f"/v1/admin/governance/archive-objects/{target_obj['id']}/verify", headers=headers
    )
    assert verified.status_code == 200, verified.text
    verified_body = verified.json()
    assert verified_body["status"] == "VERIFIED"
    assert verified_body["checksumMatches"] is True
    assert verified_body["sizeMatches"] is True
    assert verified_body["restoreRequested"] is False
    assert verified_body["actualChecksumSha256"] == snapshot["payloadHash"]

    restored = client.post(
        f"/v1/admin/governance/archive-objects/{target_obj['id']}/restore-verify",
        headers=headers,
    ).json()
    assert restored["status"] == "VERIFIED"
    assert restored["restoreRequested"] is True
    assert restored["restoreVerified"] is True
    assert restored["restoreStatus"] == "VERIFIED"
    detail_obj = client.get(
        f"/v1/admin/governance/archive-objects/{target_obj['id']}", headers=headers
    ).json()
    assert detail_obj["verificationStatus"] == "VERIFIED"
    assert detail_obj["verificationCount"] == 2
    assert detail_obj["restoreVerificationCount"] == 1
    assert detail_obj["lastRestoreVerifiedAt"]

    # 篡改归档对象 → CORRUPTED；删除 → MISSING
    archived_path.write_bytes(archived_bytes + b" ")
    corrupted = client.post(
        f"/v1/admin/governance/archive-objects/{target_obj['id']}/verify", headers=headers
    ).json()
    assert corrupted["status"] == "CORRUPTED"
    assert corrupted["checksumMatches"] is False
    assert corrupted["sizeMatches"] is False
    assert "checksum_mismatch" in corrupted["error"]
    corrupted_restore = client.post(
        f"/v1/admin/governance/archive-objects/{target_obj['id']}/restore-verify",
        headers=headers,
    ).json()
    assert corrupted_restore["restoreStatus"] == "FAILED"
    assert corrupted_restore["restoreVerified"] is False

    archived_path.unlink()
    missing = client.post(
        f"/v1/admin/governance/archive-objects/{target_obj['id']}/verify", headers=headers
    ).json()
    assert missing["status"] == "MISSING"

    batch = client.post(
        "/v1/admin/governance/archive-objects/verify-batch?limit=10", headers=headers
    )
    assert batch.status_code == 200
    batch_items = batch.json()
    assert len(batch_items) == 2
    assert all("status" in item for item in batch_items)

    for action, minimum in (
        ("governance.snapshot.create", 2),
        ("governance.archive_object.verify", 3),
        ("governance.archive_object.restore_verify", 2),
        ("governance.archive_object.verify_batch", 1),
    ):
        audit = client.get(
            f"/v1/admin/audit?action={action}&size=20", headers=headers
        ).json()
        assert audit["totalElements"] >= minimum, action


class _S3Handler(BaseHTTPRequestHandler):
    store: dict[str, bytes] = {}
    seen: list[tuple[str, str, dict[str, str]]] = []

    def log_message(self, *args) -> None:  # noqa: D401
        return

    def do_PUT(self) -> None:  # noqa: N802
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length)
        type(self).store[self.path] = body
        type(self).seen.append(("PUT", self.path, {k.lower(): v for k, v in self.headers.items()}))
        self.send_response(200)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_GET(self) -> None:  # noqa: N802
        type(self).seen.append(("GET", self.path, {k.lower(): v for k, v in self.headers.items()}))
        data = type(self).store.get(self.path)
        if data is None:
            self.send_response(404)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


class _S3Server(ThreadingHTTPServer):
    daemon_threads = True


def test_s3_archive_verify_with_mock_server(client_factory) -> None:
    _S3Handler.store = {}
    _S3Handler.seen = []
    server = _S3Server(("127.0.0.1", 0), _S3Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    port = server.server_address[1]
    try:
        client, _, _ = client_factory(
            relay_governance_archive_mode="s3",
            governance_s3_endpoint=f"http://127.0.0.1:{port}",
            governance_s3_bucket="relay-archive",
            governance_s3_prefix="governance/snapshots",
            governance_s3_region="us-east-1",
            governance_s3_access_key="test-access",
            governance_s3_secret_key="test-secret",
            relay_governance_lifecycle_retention_days=0,
        )
        headers = auth_headers(register_user(client, "admin"))
        created = client.post("/v1/admin/governance/snapshots", headers=headers).json()
        snapshot_id = created["id"]
        object_key = f"governance/snapshots/governance-snapshot-{snapshot_id}.json"
        assert created["archiveStatus"] == "ARCHIVED"
        assert created["archiveTarget"] == "S3"
        assert created["archiveLocation"] == f"s3://relay-archive/{object_key}"
        assert created["archiveError"] is None
        stored = _S3Handler.store.get(f"/relay-archive/{object_key}")
        assert stored is not None
        assert hashlib.sha256(stored).hexdigest() == created["payloadHash"]

        put_events = [item for item in _S3Handler.seen if item[0] == "PUT"]
        assert put_events
        put_headers = put_events[0][2]
        assert put_headers["authorization"].startswith(
            "AWS4-HMAC-SHA256 Credential=test-access/"
        )
        assert "SignedHeaders=content-type;host;x-amz-content-sha256;x-amz-date" in (
            put_headers["authorization"]
        )
        assert put_headers["x-amz-content-sha256"] == created["payloadHash"]
        assert put_headers["x-amz-date"]
        assert "Signature=" in put_headers["authorization"]

        objects = client.get(
            "/v1/admin/governance/archive-objects", headers=headers, params={"target": "S3"}
        ).json()
        assert len(objects) == 1
        obj = objects[0]
        assert obj["bucket"] == "relay-archive"
        assert obj["objectKey"] == object_key
        assert obj["lifecyclePolicy"] == "s3-external-no-expiry"
        assert obj["lifecycleState"] == "FOREVER"

        verified = client.post(
            f"/v1/admin/governance/archive-objects/{obj['id']}/verify", headers=headers
        ).json()
        assert verified["status"] == "VERIFIED"
        assert verified["target"] == "S3"
        get_events = [item for item in _S3Handler.seen if item[0] == "GET"]
        assert get_events
        assert get_events[0][2]["authorization"].startswith("AWS4-HMAC-SHA256")

        # 篡改对象 → CORRUPTED；还原后 restore-verify → VERIFIED
        path = f"/relay-archive/{object_key}"
        _S3Handler.store[path] = stored[:-1]
        corrupted = client.post(
            f"/v1/admin/governance/archive-objects/{obj['id']}/verify", headers=headers
        ).json()
        assert corrupted["status"] == "CORRUPTED"
        _S3Handler.store[path] = stored
        restored = client.post(
            f"/v1/admin/governance/archive-objects/{obj['id']}/restore-verify", headers=headers
        ).json()
        assert restored["status"] == "VERIFIED"
        assert restored["restoreVerified"] is True
        assert restored["restoreStatus"] == "VERIFIED"

        del _S3Handler.store[path]
        missing = client.post(
            f"/v1/admin/governance/archive-objects/{obj['id']}/verify", headers=headers
        ).json()
        assert missing["status"] == "MISSING"
    finally:
        server.shutdown()
        server.server_close()

    # 归档目标不可达 → FAILED 且不写归档对象
    failing_client, _, _ = client_factory(
        relay_governance_archive_mode="s3",
        governance_s3_endpoint="http://127.0.0.1:1",
        governance_s3_bucket="relay-archive",
        governance_s3_access_key="test-access",
        governance_s3_secret_key="test-secret",
    )
    failing_headers = headers
    failed = failing_client.post(
        "/v1/admin/governance/snapshots", headers=failing_headers
    ).json()
    assert failed["archiveStatus"] == "FAILED"
    assert failed["archiveTarget"] == "S3"
    assert failed["archiveError"]
    objects_after = failing_client.get(
        "/v1/admin/governance/archive-objects", headers=failing_headers
    ).json()
    assert all(item["snapshotId"] != failed["id"] for item in objects_after)


def test_public_chat_flow_still_works_after_governance(client_factory) -> None:
    client, _, _ = client_factory()
    headers = auth_headers(register_user(client))
    provider = client.app.state.services.provider
    provider.chat_queue.append(upstream_response(content="ok"))
    response = client.post(
        "/v1/chat/completions",
        headers=headers,
        json={"model": "auto", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert response.status_code == 200

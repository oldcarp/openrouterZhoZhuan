from __future__ import annotations

import hashlib
import json
import sqlite3
import subprocess
import sys
import uuid
from datetime import datetime, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

import bcrypt
import pytest
from sqlalchemy import create_engine, text
from sqlalchemy.engine import make_url

from app.config import Settings
from app.db import Database
from app.legacy_etl import export_legacy, import_legacy
from app.sessions import SessionService

ROOT = Path(__file__).resolve().parents[2]
TZ = ZoneInfo("Asia/Shanghai")


def _epoch_ms(local_text: str) -> int:
    naive = datetime.fromisoformat(local_text)
    return int(naive.replace(tzinfo=TZ).timestamp() * 1000)


LEGACY_DDL = """
CREATE TABLE users (
  id TEXT PRIMARY KEY, username TEXT NOT NULL UNIQUE, email TEXT NOT NULL UNIQUE,
  password_hash TEXT NOT NULL, role TEXT NOT NULL, tenant_id TEXT,
  enabled INTEGER NOT NULL, created_at TEXT, last_login_at TEXT
);
CREATE TABLE models (
  id TEXT PRIMARY KEY, name TEXT, context_length INTEGER, input_cost REAL, output_cost REAL,
  reasoning INTEGER, tools INTEGER, enabled INTEGER, modality TEXT, category TEXT,
  priority TEXT, tier TEXT, description TEXT, input_modalities TEXT,
  supported_parameters TEXT, china_available INTEGER, health_score REAL,
  updated_at TEXT, rate_limited_until TEXT, rate_limit_count INTEGER
);
CREATE TABLE api_keys (
  id TEXT PRIMARY KEY, key_hash TEXT NOT NULL UNIQUE, prefix TEXT NOT NULL,
  user_id TEXT NOT NULL, name TEXT NOT NULL, enabled INTEGER NOT NULL,
  monthly_quota INTEGER, used_quota INTEGER, rate_limit_rpm INTEGER,
  created_at TEXT, expires_at TEXT, last_used_at TEXT
);
CREATE TABLE sessions (
  id TEXT PRIMARY KEY, user_id TEXT NOT NULL, api_key_id TEXT, title TEXT,
  current_model TEXT NOT NULL, messages_json TEXT, status TEXT,
  message_count INTEGER, created_at TEXT, updated_at TEXT, expires_at TEXT
);
CREATE TABLE archived_sessions (
  id TEXT PRIMARY KEY, user_id TEXT NOT NULL, api_key_id TEXT, title TEXT,
  current_model TEXT NOT NULL, messages_json TEXT, message_count INTEGER,
  created_at TEXT, updated_at TEXT, expires_at TEXT, archived_at TEXT NOT NULL
);
CREATE TABLE api_key_quotas (
  id TEXT PRIMARY KEY, api_key_id TEXT NOT NULL, model_id TEXT NOT NULL,
  date TEXT NOT NULL, used_tokens INTEGER NOT NULL, token_limit INTEGER NOT NULL,
  request_window_used INTEGER NOT NULL, request_window_limit INTEGER NOT NULL
);
CREATE TABLE model_switches (
  id INTEGER PRIMARY KEY, switch_time TEXT NOT NULL, session_id TEXT,
  from_model TEXT, to_model TEXT, reason TEXT, status TEXT, user_id TEXT,
  api_key_id TEXT, upstream_status INTEGER, error_type TEXT, error_message TEXT,
  backoff_millis INTEGER, retry_count INTEGER
);
CREATE TABLE management_audit (
  id INTEGER PRIMARY KEY, created_at TEXT NOT NULL, actor_user_id TEXT,
  actor_api_key_id TEXT, action TEXT NOT NULL, target_type TEXT NOT NULL,
  target_id TEXT, detail_json TEXT
);
CREATE TABLE operational_events (
  id INTEGER PRIMARY KEY, event_type TEXT NOT NULL, status TEXT NOT NULL,
  source TEXT, details_json TEXT, occurred_at TEXT NOT NULL, recorded_at TEXT NOT NULL
);
CREATE TABLE operational_metrics_daily (
  id TEXT PRIMARY KEY, date TEXT NOT NULL, entry_requests INTEGER NOT NULL,
  rate_limited INTEGER NOT NULL, queue_rejected INTEGER NOT NULL,
  chat_requests INTEGER NOT NULL, chat_failures INTEGER NOT NULL,
  upstream_attempts INTEGER NOT NULL, upstream_failures INTEGER NOT NULL,
  switches INTEGER NOT NULL, cooldowns INTEGER NOT NULL, backoffs INTEGER NOT NULL,
  last_updated_at TEXT NOT NULL
);
CREATE TABLE relay_policies (
  id TEXT PRIMARY KEY, scope_type TEXT NOT NULL, scope_id TEXT NOT NULL,
  daily_token_limit INTEGER, request_window_limit INTEGER,
  scheduling_priority_limit INTEGER, scheduling_weight REAL,
  enabled INTEGER NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL
);
CREATE TABLE relay_scheduling_rules (
  name TEXT PRIMARY KEY, base_weight REAL NOT NULL, canary_weight REAL,
  canary_percent INTEGER NOT NULL, enabled INTEGER NOT NULL, description TEXT,
  created_at TEXT NOT NULL, updated_at TEXT NOT NULL
);
CREATE TABLE model_traffic_daily (
  id TEXT PRIMARY KEY, model_id TEXT NOT NULL, date TEXT NOT NULL,
  attempts INTEGER NOT NULL, successes INTEGER NOT NULL, failures INTEGER NOT NULL,
  rate_limited INTEGER NOT NULL, region_blocked INTEGER NOT NULL,
  timeouts INTEGER NOT NULL, total_latency_millis INTEGER NOT NULL,
  max_latency_millis INTEGER NOT NULL, last_updated_at TEXT NOT NULL
);
CREATE TABLE model_traffic_breakdown_daily (
  id TEXT PRIMARY KEY, model_id TEXT NOT NULL, pool TEXT NOT NULL,
  request_type TEXT NOT NULL, date TEXT NOT NULL, attempts INTEGER NOT NULL,
  successes INTEGER NOT NULL, failures INTEGER NOT NULL, rate_limited INTEGER NOT NULL,
  region_blocked INTEGER NOT NULL, timeouts INTEGER NOT NULL,
  total_latency_millis INTEGER NOT NULL, max_latency_millis INTEGER NOT NULL,
  last_updated_at TEXT NOT NULL
);
CREATE TABLE model_traffic_hourly (
  id TEXT PRIMARY KEY, model_id TEXT NOT NULL, pool TEXT NOT NULL,
  request_type TEXT NOT NULL, hour_start TEXT NOT NULL, attempts INTEGER NOT NULL,
  successes INTEGER NOT NULL, failures INTEGER NOT NULL, rate_limited INTEGER NOT NULL,
  region_blocked INTEGER NOT NULL, timeouts INTEGER NOT NULL,
  total_latency_millis INTEGER NOT NULL, max_latency_millis INTEGER NOT NULL,
  prompt_tokens INTEGER, completion_tokens INTEGER, total_tokens INTEGER,
  usage_samples INTEGER, total_cost_usd REAL, latency_le_100 INTEGER,
  latency_le_250 INTEGER, latency_le_500 INTEGER, latency_le_1000 INTEGER,
  latency_le_2000 INTEGER, latency_le_5000 INTEGER, latency_le_10000 INTEGER,
  latency_le_30000 INTEGER, latency_le_60000 INTEGER, latency_gt_60000 INTEGER,
  last_updated_at TEXT NOT NULL
);
CREATE TABLE governance_report_snapshots (
  id TEXT PRIMARY KEY, generated_at TEXT NOT NULL, trigger_type TEXT NOT NULL,
  window_days INTEGER NOT NULL, horizon_days INTEGER NOT NULL,
  hourly_days INTEGER NOT NULL, hourly_horizon_hours INTEGER NOT NULL,
  dataset_count INTEGER NOT NULL, total_rows INTEGER NOT NULL,
  eligible_rows INTEGER NOT NULL, archive_status TEXT NOT NULL,
  archive_target TEXT, archive_location TEXT, archive_error TEXT,
  payload_hash TEXT NOT NULL, payload_size_bytes INTEGER NOT NULL,
  payload_json TEXT NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL
);
CREATE TABLE governance_archive_objects (
  id TEXT PRIMARY KEY, snapshot_id TEXT NOT NULL, target TEXT NOT NULL,
  location TEXT NOT NULL, object_key TEXT NOT NULL, bucket TEXT,
  checksum_sha256 TEXT NOT NULL, size_bytes INTEGER NOT NULL,
  verification_status TEXT NOT NULL, verification_method TEXT,
  last_verified_at TEXT, last_verification_error TEXT,
  verification_count INTEGER NOT NULL, restore_status TEXT NOT NULL,
  last_restore_verified_at TEXT, restore_verification_count INTEGER NOT NULL,
  lifecycle_policy TEXT NOT NULL, lifecycle_retention_days INTEGER NOT NULL,
  lifecycle_expires_at TEXT, archived_at TEXT NOT NULL,
  created_at TEXT NOT NULL, updated_at TEXT NOT NULL
);
CREATE TABLE calibration_experiments (
  id TEXT PRIMARY KEY, version INTEGER NOT NULL, mode TEXT NOT NULL,
  parameter TEXT NOT NULL, target_rule TEXT, baseline_value TEXT,
  candidate_value TEXT NOT NULL, canary_percent INTEGER NOT NULL,
  duration_minutes INTEGER NOT NULL, min_samples INTEGER NOT NULL, plan_id TEXT,
  stop_on_active_alert INTEGER, stop_when_min_samples_reached INTEGER,
  max_failure_rate_increase REAL, max_rate_limit_rate_increase REAL,
  max_absolute_failure_rate REAL, max_absolute_rate_limit_rate REAL,
  max_latency_increase_ratio REAL, status TEXT NOT NULL, outcome TEXT,
  decision_reason TEXT, active_slot TEXT, previous_overridden INTEGER NOT NULL,
  previous_base_weight REAL, previous_canary_weight REAL,
  previous_canary_percent INTEGER, previous_enabled INTEGER,
  previous_description TEXT, applied_base_weight REAL,
  applied_canary_weight REAL, applied_canary_percent INTEGER,
  created_by TEXT, notes TEXT NOT NULL, created_at TEXT NOT NULL,
  started_at TEXT NOT NULL, ends_at TEXT NOT NULL, ended_at TEXT, promoted_at TEXT
);
CREATE TABLE calibration_experiment_metrics_daily (
  id TEXT PRIMARY KEY, experiment_id TEXT NOT NULL, variant TEXT NOT NULL,
  date TEXT NOT NULL, attempts INTEGER NOT NULL, successes INTEGER NOT NULL,
  failures INTEGER NOT NULL, rate_limited INTEGER NOT NULL,
  total_latency_millis INTEGER NOT NULL, last_updated_at TEXT NOT NULL
);
CREATE TABLE calibration_experiment_plans (
  id TEXT PRIMARY KEY, version INTEGER NOT NULL, mode TEXT NOT NULL,
  parameter TEXT NOT NULL, candidate_value TEXT NOT NULL,
  canary_percent INTEGER NOT NULL, duration_minutes INTEGER NOT NULL,
  min_samples INTEGER NOT NULL, notes TEXT NOT NULL,
  stop_on_active_alert INTEGER NOT NULL,
  stop_when_min_samples_reached INTEGER NOT NULL,
  max_failure_rate_increase REAL, max_rate_limit_rate_increase REAL,
  max_absolute_failure_rate REAL, max_absolute_rate_limit_rate REAL,
  max_latency_increase_ratio REAL, scheduled_at TEXT NOT NULL,
  enabled INTEGER NOT NULL, status TEXT NOT NULL, experiment_id TEXT,
  last_error TEXT, created_by TEXT, created_at TEXT NOT NULL,
  started_at TEXT, ended_at TEXT, updated_at TEXT NOT NULL
);
"""


def _insert(conn: sqlite3.Connection, table: str, values: dict) -> None:
    keys = list(values)
    sql = f'INSERT INTO "{table}" ({", ".join(keys)}) VALUES ({", ".join("?" for _ in keys)})'
    conn.execute(sql, [values[key] for key in keys])


def build_legacy_db(
    path: Path, *, password: str = "AdminPass123!", raw_key: str = "ork_legacy_key_123456"
) -> dict:
    if path.exists():
        path.unlink()
    conn = sqlite3.connect(path)
    conn.executescript(LEGACY_DDL)
    password_hash = bcrypt.hashpw(password.encode("utf-8"), bcrypt.gensalt()).decode("utf-8")
    key_hash = hashlib.sha256(raw_key.encode("utf-8")).hexdigest()
    today = datetime.now(TZ).date().isoformat()
    yesterday = (datetime.now(TZ).date() - timedelta(days=1)).isoformat()
    now_text = "2026-12-21 12:00:00"
    payload_json = json.dumps(
        {"generatedAt": now_text, "governanceReport": {"datasets": []}, "hourlyCapacity": None},
        ensure_ascii=False,
        separators=(",", ":"),
    )
    payload_bytes = payload_json.encode("utf-8")
    payload_hash = hashlib.sha256(payload_bytes).hexdigest()

    _insert(
        conn,
        "users",
        {
            "id": "u-admin-1",
            "username": "admin",
            "email": "admin@legacy.test",
            "password_hash": password_hash,
            "role": "ADMIN",
            "tenant_id": "default",
            "enabled": 1,
            "created_at": "2026-12-21 00:30:00",
            "last_login_at": None,
        },
    )
    _insert(
        conn,
        "users",
        {
            "id": "u-alice-2",
            "username": "alice",
            "email": "alice@legacy.test",
            "password_hash": password_hash,
            "role": "USER",
            "tenant_id": "tenant-a",
            "enabled": 1,
            "created_at": "2026-12-20 23:59:59",
            "last_login_at": "2026-12-21 08:15:00",
        },
    )
    _insert(
        conn,
        "models",
        {
            "id": "z-ai/glm-5.3:free",
            "name": "GLM Legacy",
            "context_length": 131072,
            "input_cost": 0.0,
            "output_cost": 0.0,
            "reasoning": 1,
            "tools": 1,
            "enabled": 0,
            "modality": "text",
            "category": "TEXT_PRIMARY",
            "priority": "0",
            "tier": "PRIMARY",
            "description": "legacy model",
            "input_modalities": '["text"]',
            "supported_parameters": '["tools","reasoning"]',
            "china_available": 1,
            "health_score": 87.5,
            "updated_at": "2026-12-21 10:00:00",
            "rate_limited_until": None,
            "rate_limit_count": 2,
        },
    )
    _insert(
        conn,
        "api_keys",
        {
            "id": "k-legacy-1",
            "key_hash": key_hash,
            "prefix": "ork_legacy",
            "user_id": "u-admin-1",
            "name": "primary",
            "enabled": 1,
            "monthly_quota": 500,
            "used_quota": 12,
            "rate_limit_rpm": 30,
            "created_at": "2026-12-20 10:00:00",
            "expires_at": None,
            "last_used_at": None,
        },
    )
    _insert(
        conn,
        "sessions",
        {
            "id": "s-active-1",
            "user_id": "u-alice-2",
            "api_key_id": "k-legacy-1",
            "title": "legacy chat",
            "current_model": "z-ai/glm-5.3:free",
            "messages_json": json.dumps(
                [
                    {"role": "user", "content": "hi"},
                    {
                        "role": "assistant",
                        "content": "hello",
                        "model": "z-ai/glm-5.3:free",
                        "upstream_model": "z-ai/glm-5.3",
                    },
                ],
                ensure_ascii=False,
            ),
            "status": "active",
            "message_count": 2,
            "created_at": "2026-12-21 09:00:00",
            "updated_at": "2026-12-21 09:05:00",
            "expires_at": None,
        },
    )
    archived_messages = json.dumps(
        [
            {"role": "user", "content": "old"},
            {"role": "assistant", "content": "archived", "model": "z-ai/glm-5.3:free"},
        ],
        ensure_ascii=False,
    )
    _insert(
        conn,
        "archived_sessions",
        {
            "id": "s-arch-1",
            "user_id": "u-alice-2",
            "api_key_id": "k-legacy-1",
            "title": "archived chat",
            "current_model": "z-ai/glm-5.3:free",
            "messages_json": archived_messages,
            "message_count": 2,
            "created_at": "2026-12-01 09:00:00",
            "updated_at": "2026-12-02 09:00:00",
            "expires_at": None,
            "archived_at": "2026-12-21 09:00:00",
        },
    )
    _insert(
        conn,
        "api_key_quotas",
        {
            "id": "q-today",
            "api_key_id": "k-legacy-1",
            "model_id": "z-ai/glm-5.3:free",
            "date": today,
            "used_tokens": 120,
            "token_limit": 1000,
            "request_window_used": 3,
            "request_window_limit": 100,
        },
    )
    _insert(
        conn,
        "api_key_quotas",
        {
            "id": "q-yday",
            "api_key_id": "k-legacy-1",
            "model_id": "z-ai/glm-5.3:free",
            "date": yesterday,
            "used_tokens": 50,
            "token_limit": 1000,
            "request_window_used": 1,
            "request_window_limit": 100,
        },
    )
    _insert(
        conn,
        "model_switches",
        {
            "id": 1,
            "switch_time": "2026-12-21 10:00:00",
            "session_id": "s-active-1",
            "from_model": "a/one:free",
            "to_model": "b/two:free",
            "reason": "rate_limited",
            "status": "success",
            "user_id": "u-alice-2",
            "api_key_id": "k-legacy-1",
            "upstream_status": 429,
            "error_type": "rate_limited",
            "error_message": "限流",
            "backoff_millis": 30000,
            "retry_count": 1,
        },
    )
    _insert(
        conn,
        "model_switches",
        {
            "id": 2,
            "switch_time": "2026-12-21 11:00:00",
            "session_id": None,
            "from_model": "b/two:free",
            "to_model": "c/three:free",
            "reason": "region_blocked",
            "status": "success",
            "user_id": "u-alice-2",
            "api_key_id": "k-legacy-1",
            "upstream_status": 403,
            "error_type": "region_blocked",
            "error_message": "区域",
            "backoff_millis": None,
            "retry_count": 1,
        },
    )
    for audit_id in (1, 2, 3):
        _insert(
            conn,
            "management_audit",
            {
                "id": audit_id,
                "created_at": f"2026-12-21 0{audit_id}:00:00",
                "actor_user_id": "u-admin-1",
                "actor_api_key_id": None,
                "action": f"legacy.action{audit_id}",
                "target_type": "LEGACY",
                "target_id": f"t-{audit_id}",
                "detail_json": '{"ok":true}',
            },
        )
    _insert(
        conn,
        "operational_events",
        {
            "id": 1,
            "event_type": "legacy.event",
            "status": "success",
            "source": "test",
            "details_json": '{"foo":"bar"}',
            "occurred_at": "2026-12-21 11:30:00",
            "recorded_at": "2026-12-21 11:30:05",
        },
    )
    _insert(
        conn,
        "operational_metrics_daily",
        {
            "id": "omd-1",
            "date": today,
            "entry_requests": 9,
            "rate_limited": 1,
            "queue_rejected": 0,
            "chat_requests": 5,
            "chat_failures": 1,
            "upstream_attempts": 6,
            "upstream_failures": 1,
            "switches": 1,
            "cooldowns": 1,
            "backoffs": 1,
            "last_updated_at": now_text,
        },
    )
    _insert(
        conn,
        "relay_policies",
        {
            "id": "API_KEY:k-legacy-1",
            "scope_type": "API_KEY",
            "scope_id": "k-legacy-1",
            "daily_token_limit": 5000,
            "request_window_limit": 50,
            "scheduling_priority_limit": 9,
            "scheduling_weight": 2.5,
            "enabled": 1,
            "created_at": now_text,
            "updated_at": now_text,
        },
    )
    _insert(
        conn,
        "relay_scheduling_rules",
        {
            "name": "health",
            "base_weight": 2.5,
            "canary_weight": 3.0,
            "canary_percent": 10,
            "enabled": 1,
            "description": "legacy override",
            "created_at": now_text,
            "updated_at": now_text,
        },
    )
    _insert(
        conn,
        "model_traffic_daily",
        {
            "id": "td-1",
            "model_id": "z-ai/glm-5.3:free",
            "date": today,
            "attempts": 5,
            "successes": 4,
            "failures": 1,
            "rate_limited": 1,
            "region_blocked": 0,
            "timeouts": 0,
            "total_latency_millis": 2500,
            "max_latency_millis": 900,
            "last_updated_at": now_text,
        },
    )
    _insert(
        conn,
        "model_traffic_breakdown_daily",
        {
            "id": "tbd-1",
            "model_id": "z-ai/glm-5.3:free",
            "pool": "text",
            "request_type": "STANDARD",
            "date": yesterday,
            "attempts": 2,
            "successes": 2,
            "failures": 0,
            "rate_limited": 0,
            "region_blocked": 0,
            "timeouts": 0,
            "total_latency_millis": 800,
            "max_latency_millis": 500,
            "last_updated_at": now_text,
        },
    )
    _insert(
        conn,
        "model_traffic_hourly",
        {
            "id": "th-1",
            "model_id": "z-ai/glm-5.3:free",
            "pool": "text",
            "request_type": "STANDARD",
            "hour_start": "2026-12-21 10:00:00",
            "attempts": 2,
            "successes": 2,
            "failures": 0,
            "rate_limited": 0,
            "region_blocked": 0,
            "timeouts": 0,
            "total_latency_millis": 500,
            "max_latency_millis": 300,
            "prompt_tokens": None,
            "completion_tokens": None,
            "total_tokens": None,
            "usage_samples": None,
            "total_cost_usd": None,
            "latency_le_100": None,
            "latency_le_250": None,
            "latency_le_500": 1,
            "latency_le_1000": 1,
            "latency_le_2000": None,
            "latency_le_5000": None,
            "latency_le_10000": None,
            "latency_le_30000": None,
            "latency_le_60000": None,
            "latency_gt_60000": None,
            "last_updated_at": now_text,
        },
    )
    _insert(
        conn,
        "governance_report_snapshots",
        {
            "id": "snap-1",
            "generated_at": now_text,
            "trigger_type": "MANUAL",
            "window_days": 14,
            "horizon_days": 7,
            "hourly_days": 7,
            "hourly_horizon_hours": 24,
            "dataset_count": 10,
            "total_rows": 20,
            "eligible_rows": 3,
            "archive_status": "ARCHIVED",
            "archive_target": "LOCAL",
            "archive_location": "old/snapshots/snapshot-snap-1.json",
            "archive_error": None,
            "payload_hash": payload_hash,
            "payload_size_bytes": len(payload_bytes),
            "payload_json": payload_json,
            "created_at": now_text,
            "updated_at": now_text,
        },
    )
    _insert(
        conn,
        "governance_archive_objects",
        {
            "id": "obj-1",
            "snapshot_id": "snap-1",
            "target": "LOCAL",
            "location": "old/snapshots/snapshot-snap-1.json",
            "object_key": "snapshot-snap-1.json",
            "bucket": None,
            "checksum_sha256": payload_hash,
            "size_bytes": len(payload_bytes),
            "verification_status": "VERIFIED",
            "verification_method": "SHA256",
            "last_verified_at": now_text,
            "last_verification_error": None,
            "verification_count": 1,
            "restore_status": "VERIFIED",
            "last_restore_verified_at": now_text,
            "restore_verification_count": 1,
            "lifecycle_policy": "local-retain-365",
            "lifecycle_retention_days": 365,
            "lifecycle_expires_at": None,
            "archived_at": now_text,
            "created_at": now_text,
            "updated_at": now_text,
        },
    )
    _insert(
        conn,
        "calibration_experiments",
        {
            "id": "exp-1",
            "version": 1,
            "mode": "OBSERVATION",
            "parameter": "relay.alert.minimum-samples",
            "target_rule": None,
            "baseline_value": None,
            "candidate_value": "10.0000",
            "canary_percent": 0,
            "duration_minutes": 60,
            "min_samples": 5,
            "plan_id": "plan-1",
            "stop_on_active_alert": 1,
            "stop_when_min_samples_reached": 0,
            "max_failure_rate_increase": None,
            "max_rate_limit_rate_increase": None,
            "max_absolute_failure_rate": None,
            "max_absolute_rate_limit_rate": None,
            "max_latency_increase_ratio": None,
            "status": "COMPLETED",
            "outcome": "observation_completed",
            "decision_reason": "target_samples_reached",
            "active_slot": None,
            "previous_overridden": 0,
            "previous_base_weight": None,
            "previous_canary_weight": None,
            "previous_canary_percent": None,
            "previous_enabled": None,
            "previous_description": None,
            "applied_base_weight": None,
            "applied_canary_weight": None,
            "applied_canary_percent": None,
            "created_by": "u-admin-1",
            "notes": "legacy",
            "created_at": "2026-12-21 09:00:00",
            "started_at": "2026-12-21 09:00:00",
            "ends_at": "2026-12-21 10:00:00",
            "ended_at": "2026-12-21 09:30:00",
            "promoted_at": None,
        },
    )
    _insert(
        conn,
        "calibration_experiment_metrics_daily",
        {
            "id": "cem-1",
            "experiment_id": "exp-1",
            "variant": "OBSERVATION",
            "date": today,
            "attempts": 5,
            "successes": 5,
            "failures": 0,
            "rate_limited": 0,
            "total_latency_millis": 600,
            "last_updated_at": now_text,
        },
    )
    _insert(
        conn,
        "calibration_experiment_plans",
        {
            "id": "plan-1",
            "version": 0,
            "mode": "OBSERVATION",
            "parameter": "relay.alert.minimum-samples",
            "candidate_value": "10.0000",
            "canary_percent": 0,
            "duration_minutes": 60,
            "min_samples": 5,
            "notes": "legacy plan",
            "stop_on_active_alert": 1,
            "stop_when_min_samples_reached": 0,
            "max_failure_rate_increase": None,
            "max_rate_limit_rate_increase": None,
            "max_absolute_failure_rate": None,
            "max_absolute_rate_limit_rate": None,
            "max_latency_increase_ratio": None,
            "scheduled_at": "2026-12-22 09:00:00",
            "enabled": 1,
            "status": "PENDING",
            "experiment_id": "exp-1",
            "last_error": None,
            "created_by": "u-admin-1",
            "created_at": "2026-12-21 08:00:00",
            "started_at": None,
            "ended_at": None,
            "updated_at": "2026-12-21 08:00:00",
        },
    )
    conn.execute(
        "CREATE TABLE relay_locks (lock_key TEXT PRIMARY KEY, owner_id TEXT, expires_at INTEGER)"
    )
    conn.execute("CREATE TABLE legacy_custom (id INTEGER PRIMARY KEY, note TEXT)")
    conn.commit()
    conn.close()
    return {
        "password": password,
        "raw_key": raw_key,
        "key_hash": key_hash,
        "payload": payload_bytes,
        "today": today,
        "archived_messages": archived_messages,
    }


def test_export_import_sqlite_full_report_and_restore(client_factory, tmp_path: Path) -> None:
    legacy_path = tmp_path / "legacy.db"
    info = build_legacy_db(legacy_path)
    before_hash = hashlib.sha256(legacy_path.read_bytes()).hexdigest()

    export_dir = tmp_path / "export"
    manifest = export_legacy(str(legacy_path), export_dir, timezone_name="Asia/Shanghai")
    assert hashlib.sha256(legacy_path.read_bytes()).hexdigest() == before_hash
    assert manifest["format"] == "workbuddy-relay-legacy-export"
    assert manifest["source"]["kind"] == "sqlite"
    assert all(item["present"] for item in manifest["tables"].values())
    assert "relay_locks" in manifest["ignoredSourceTables"]
    assert "legacy_custom" in manifest["ignoredSourceTables"]
    assert manifest["tables"]["users"]["rowCount"] == 2
    assert manifest["tables"]["management_audit"]["rowCount"] == 3
    assert len(manifest["tables"]["users"]["normalizedSha256"]) == 64

    target_path = tmp_path / "target.db"
    dry = import_legacy(export_dir, str(target_path), dry_run=True)
    assert dry["passed"] is True and dry["executed"] is False
    assert not target_path.exists()

    old_snap_dir = tmp_path / "old-snapshots"
    old_snap_dir.mkdir()
    (old_snap_dir / "snapshot-snap-1.json").write_bytes(info["payload"])
    new_snap_dir = tmp_path / "new-snapshots"

    report = import_legacy(
        export_dir,
        str(target_path),
        login_check=("admin", info["password"]),
        api_key_check=info["raw_key"],
        snapshot_files_source=old_snap_dir,
        snapshot_files_target=new_snap_dir,
    )
    assert report["passed"] is True
    assert report["executed"] is True
    assert report["checks"]["rowCountsMatch"] is True
    assert report["checks"]["rowHashesMatch"] is True
    assert report["checks"]["loginCheck"]["performed"] is True
    assert report["checks"]["loginCheck"]["passed"] is True
    assert report["checks"]["apiKeyCheck"]["performed"] is True
    assert report["checks"]["apiKeyCheck"]["passed"] is True
    assert report["checks"]["apiKeyCheck"]["apiKeyId"] == "k-legacy-1"
    assert report["checks"]["archivedSessionCheck"]["sampleId"] == "s-arch-1"
    assert report["checks"]["archivedSessionCheck"]["readable"] is True
    assert report["checks"]["archivedSessionCheck"]["restoreEligible"] is True
    assert report["checks"]["auditPagination"]["sourceTotal"] == 3
    assert report["checks"]["auditPagination"]["match"] is True
    assert report["checks"]["switchPagination"]["sourceTotal"] == 2
    assert report["checks"]["switchPagination"]["match"] is True
    assert report["checks"]["quotaToday"]["date"] == info["today"]
    assert report["checks"]["quotaToday"]["sourceTokens"] == 120
    assert report["checks"]["quotaToday"]["match"] is True
    assert report["snapshotFiles"]["copied"] == 1
    assert report["snapshotFiles"]["verified"] == 1
    assert report["snapshotFiles"]["failed"] == 0
    report_text = json.dumps(report, ensure_ascii=False)
    assert info["password"] not in report_text
    assert info["raw_key"] not in report_text

    copied_file = new_snap_dir / "snapshot-snap-1.json"
    assert copied_file.read_bytes() == info["payload"]
    database = Database(f"sqlite:///{target_path.as_posix()}")
    try:
        with database.engine.connect() as conn:
            user = conn.execute(text("SELECT * FROM users WHERE id='u-admin-1'")).mappings().first()
            assert user["created_at"] == _epoch_ms("2026-12-21T00:30:00")
            alice = (
                conn.execute(text("SELECT * FROM users WHERE id='u-alice-2'")).mappings().first()
            )
            assert alice["created_at"] == _epoch_ms("2026-12-20T23:59:59")
            assert alice["tenant_id"] == "tenant-a"
            model_row = (
                conn.execute(text("SELECT * FROM models WHERE id='z-ai/glm-5.3:free'"))
                .mappings()
                .first()
            )
            assert bool(model_row["enabled"]) is False
            assert model_row["priority"] == "0"
            assert model_row["health_score"] == 87.5
            assert model_row["updated_at"] == _epoch_ms("2026-12-21T10:00:00")
            hourly = conn.execute(text("SELECT * FROM model_traffic_hourly")).mappings().first()
            assert hourly["hour_start"] == _epoch_ms("2026-12-21T10:00:00")
            assert hourly["prompt_tokens"] == 0
            assert hourly["total_cost_usd"] == 0.0
            assert hourly["latency_le_100"] == 0 and hourly["latency_le_500"] == 1
            audit_rows = conn.execute(text("SELECT id FROM management_audit ORDER BY id")).all()
            assert [row[0] for row in audit_rows] == [1, 2, 3]
            for table in (
                "sessions",
                "archived_sessions",
                "api_key_quotas",
                "model_switches",
                "operational_events",
                "operational_metrics_daily",
                "relay_policies",
                "relay_scheduling_rules",
                "model_traffic_daily",
                "model_traffic_breakdown_daily",
                "governance_report_snapshots",
                "governance_archive_objects",
                "calibration_experiments",
                "calibration_experiment_metrics_daily",
                "calibration_experiment_plans",
            ):
                count = conn.execute(text(f'SELECT COUNT(*) FROM "{table}"')).scalar()
                assert count >= 1, table
            object_row = (
                conn.execute(
                    text("SELECT location FROM governance_archive_objects WHERE id='obj-1'")
                )
                .mappings()
                .first()
            )
            assert Path(object_row["location"]) == copied_file.resolve()
            archived = (
                conn.execute(
                    text("SELECT messages_json FROM archived_sessions WHERE id='s-arch-1'")
                )
                .mappings()
                .first()
            )
            assert archived["messages_json"] == info["archived_messages"]
    finally:
        database.dispose()

    # 导入后归档会话可由 SessionService 读取并恢复
    settings = Settings(runtime_mode="test", data_dir=tmp_path)
    session_db = Database(f"sqlite:///{target_path.as_posix()}")
    try:
        service = SessionService(session_db, settings)
        archived_view = service.get_archived("s-arch-1")
        assert archived_view["id"] == "s-arch-1" and archived_view["status"] == "archived"
        assert archived_view["messages"][1]["content"] == "archived"
        assert "archivedAt" in archived_view
        restored = service.restore_archived("s-arch-1")
        assert restored["id"] == "s-arch-1"
        with session_db.engine.connect() as conn:
            active = conn.execute(
                text("SELECT messages_json FROM sessions WHERE id='s-arch-1'")
            ).first()
            assert active is not None and active[0] == info["archived_messages"]
            still_archived = conn.execute(
                text("SELECT COUNT(*) FROM archived_sessions WHERE id='s-arch-1'")
            ).scalar()
            assert still_archived == 0
    finally:
        session_db.dispose()

    # 非空目标默认拒绝覆盖；显式 replace-existing 可幂等重导
    with pytest.raises(RuntimeError):
        import_legacy(export_dir, str(target_path))
    replace_report = import_legacy(
        export_dir,
        str(target_path),
        replace_existing=True,
        login_check=("admin", info["password"]),
        api_key_check=info["raw_key"],
    )
    assert replace_report["passed"] is True
    assert replace_report["checks"]["rowCountsMatch"] is True
    with Database(f"sqlite:///{target_path.as_posix()}").engine.connect() as conn:
        assert conn.execute(text("SELECT COUNT(*) FROM users")).scalar() == 2
        assert conn.execute(text("SELECT COUNT(*) FROM management_audit")).scalar() == 3
        assert conn.execute(text("SELECT COUNT(*) FROM archived_sessions")).scalar() == 1


def test_absent_tables_dry_run_and_cli_scripts(tmp_path: Path) -> None:
    minimal = tmp_path / "minimal-legacy.db"
    conn = sqlite3.connect(minimal)
    conn.executescript(
        """
        CREATE TABLE users (
          id TEXT PRIMARY KEY, username TEXT, email TEXT, password_hash TEXT,
          role TEXT, tenant_id TEXT, enabled INTEGER, created_at TEXT, last_login_at TEXT
        );
        CREATE TABLE api_keys (
          id TEXT PRIMARY KEY, key_hash TEXT, prefix TEXT, user_id TEXT, name TEXT,
          enabled INTEGER, monthly_quota INTEGER, used_quota INTEGER,
          rate_limit_rpm INTEGER, created_at TEXT, expires_at TEXT, last_used_at TEXT
        );
        """
    )
    password_hash = bcrypt.hashpw(b"MinimalPass1!", bcrypt.gensalt()).decode("utf-8")
    conn.execute(
        "INSERT INTO users VALUES (?,?,?,?,?,?,?,?,?)",
        (
            "u1",
            "admin",
            "a@test",
            password_hash,
            "ADMIN",
            "default",
            1,
            "2026-12-21 08:00:00",
            None,
        ),
    )
    conn.execute(
        "INSERT INTO api_keys VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            "k1",
            hashlib.sha256(b"ork_minimal_key").hexdigest(),
            "ork_min",
            "u1",
            "k",
            1,
            0,
            0,
            0,
            "2026-12-21 08:00:00",
            None,
            None,
        ),
    )
    conn.commit()
    conn.close()

    export_dir = tmp_path / "minimal-export"
    export_script = ROOT / "scripts" / "legacy_export.py"
    etl_script = ROOT / "scripts" / "legacy_etl.py"
    result = subprocess.run(
        [sys.executable, str(export_script), "--source", str(minimal), "--output", str(export_dir)],
        capture_output=True,
        text=True,
        cwd=str(ROOT),
        check=False,
    )
    assert result.returncode == 0, result.stderr
    summary = json.loads(result.stdout.strip())
    assert summary["presentTables"] == 2
    assert summary["absentTables"] == 18
    manifest = json.loads((export_dir / "manifest.json").read_text(encoding="utf-8"))
    assert manifest["tables"]["sessions"]["present"] is False

    target = tmp_path / "minimal-target.db"
    report_path = tmp_path / "report.json"
    result = subprocess.run(
        [
            sys.executable,
            str(etl_script),
            "--input",
            str(export_dir),
            "--target",
            str(target),
            "--check-login",
            "admin:MinimalPass1!",
            "--check-api-key",
            "ork_minimal_key",
            "--report",
            str(report_path),
        ],
        capture_output=True,
        text=True,
        cwd=str(ROOT),
        check=False,
    )
    assert result.returncode == 0, result.stderr
    assert "passed=True" in result.stdout
    report = json.loads(report_path.read_text(encoding="utf-8"))
    assert report["passed"] is True
    statuses = {item["table"]: item["status"] for item in report["tables"]}
    assert statuses["users"] == "imported"
    assert statuses["sessions"] == "absent_in_source"
    assert report["checks"]["loginCheck"]["passed"] is True
    assert report["checks"]["apiKeyCheck"]["passed"] is True
    assert report["checks"]["auditPagination"]["sourceTotal"] == 0

    wrong_login = subprocess.run(
        [
            sys.executable,
            str(etl_script),
            "--input",
            str(export_dir),
            "--target",
            str(target),
            "--replace-existing",
            "--check-login",
            "admin:WrongPassword!",
        ],
        capture_output=True,
        text=True,
        cwd=str(ROOT),
        check=False,
    )
    assert wrong_login.returncode == 1
    conflict = subprocess.run(
        [sys.executable, str(etl_script), "--input", str(export_dir), "--target", str(target)],
        capture_output=True,
        text=True,
        cwd=str(ROOT),
        check=False,
    )
    assert conflict.returncode == 1
    assert "--replace-existing" in conflict.stderr


PG_ADMIN_URL = __import__("os").environ.get("TEST_DATABASE_URL", "").strip()


@pytest.mark.skipif(not PG_ADMIN_URL, reason="TEST_DATABASE_URL not configured")
def test_postgres_source_and_target_roundtrip(tmp_path: Path) -> None:
    admin_url = make_url(PG_ADMIN_URL)
    source_name = f"wb_relay_legacy_{uuid.uuid4().hex[:10]}"
    target_name = f"wb_relay_target_{uuid.uuid4().hex[:10]}"
    admin_engine = create_engine(admin_url, isolation_level="AUTOCOMMIT")
    created: list[str] = []
    try:
        for name in (source_name, target_name):
            with admin_engine.connect() as conn:
                conn.execute(text(f'CREATE DATABASE "{name}"'))
            created.append(name)
        source_url = admin_url.set(database=source_name).render_as_string(hide_password=False)
        target_url = admin_url.set(database=target_name).render_as_string(hide_password=False)
        source_engine = create_engine(source_url)
        password_hash = bcrypt.hashpw(b"PgPass123!", bcrypt.gensalt()).decode("utf-8")
        key_hash = hashlib.sha256(b"ork_pg_key").hexdigest()
        today = datetime.now(TZ).date()
        with source_engine.begin() as conn:
            conn.execute(
                text(
                    "CREATE TABLE users (id TEXT PRIMARY KEY, username TEXT, email TEXT, "
                    "password_hash TEXT, role TEXT, tenant_id TEXT, enabled BOOLEAN, "
                    "created_at TIMESTAMP, last_login_at TIMESTAMP)"
                )
            )
            conn.execute(
                text(
                    "CREATE TABLE api_keys (id TEXT PRIMARY KEY, key_hash TEXT, prefix TEXT, "
                    "user_id TEXT, name TEXT, enabled BOOLEAN, monthly_quota INTEGER, "
                    "used_quota INTEGER, rate_limit_rpm INTEGER, created_at TIMESTAMP, "
                    "expires_at TIMESTAMP, last_used_at TIMESTAMP)"
                )
            )
            conn.execute(
                text(
                    "CREATE TABLE management_audit (id BIGSERIAL PRIMARY KEY, "
                    "created_at TIMESTAMP NOT NULL, "
                    "actor_user_id TEXT, actor_api_key_id TEXT, action TEXT NOT NULL, "
                    "target_type TEXT NOT NULL, target_id TEXT, detail_json TEXT)"
                )
            )
            conn.execute(
                text(
                    "CREATE TABLE api_key_quotas (id TEXT PRIMARY KEY, api_key_id TEXT NOT NULL, "
                    "model_id TEXT NOT NULL, date DATE NOT NULL, used_tokens INTEGER NOT NULL, "
                    "token_limit INTEGER NOT NULL, request_window_used INTEGER NOT NULL, "
                    "request_window_limit INTEGER NOT NULL)"
                )
            )
            conn.execute(
                text(
                    "CREATE TABLE model_switches (id BIGSERIAL PRIMARY KEY, "
                    "switch_time TIMESTAMP NOT NULL, "
                    "session_id TEXT, from_model TEXT, to_model TEXT, reason TEXT, status TEXT, "
                    "user_id TEXT, api_key_id TEXT, upstream_status INTEGER, error_type TEXT, "
                    "error_message TEXT, backoff_millis BIGINT, retry_count BIGINT)"
                )
            )
            conn.execute(
                text(
                    "INSERT INTO users VALUES (:id,:u,:e,:p,'ADMIN','default',true,"
                    "'2026-12-21 00:30:00',NULL)"
                ),
                {"id": "u-pg", "u": "admin", "e": "pg@test", "p": password_hash},
            )
            conn.execute(
                text(
                    "INSERT INTO api_keys VALUES ('k-pg',:h,'ork_pg','u-pg','primary',true,"
                    "0,0,0,'2026-12-21 08:00:00',NULL,NULL)"
                ),
                {"h": key_hash},
            )
            conn.execute(
                text("INSERT INTO api_key_quotas VALUES ('q-pg','k-pg','m-pg',:d,77,1000,2,100)"),
                {"d": today},
            )
            conn.execute(
                text(
                    "INSERT INTO management_audit (created_at, action, target_type) VALUES "
                    "('2026-12-21 09:00:00','pg.action','LEGACY'),"
                    "('2026-12-21 09:05:00','pg.action2','LEGACY')"
                )
            )
            conn.execute(
                text(
                    "INSERT INTO model_switches (switch_time, reason, status) VALUES "
                    "('2026-12-21 09:00:00','rate_limited','success')"
                )
            )
        source_engine.dispose()

        export_dir = tmp_path / "pg-export"
        manifest = export_legacy(source_url, export_dir, timezone_name="Asia/Shanghai")
        assert manifest["source"]["kind"] == "postgresql"
        assert "***" in manifest["source"]["label"]
        assert manifest["tables"]["users"]["rowCount"] == 1
        assert manifest["tables"]["relay_policies"]["present"] is False
        assert (export_dir / "data" / "users.jsonl").is_file()

        report = import_legacy(
            export_dir,
            target_url,
            login_check=("admin", "PgPass123!"),
            api_key_check="ork_pg_key",
        )
        assert report["passed"] is True
        assert report["target"]["kind"] == "postgresql"
        assert report["checks"]["rowCountsMatch"] is True
        assert report["checks"]["rowHashesMatch"] is True
        assert report["checks"]["loginCheck"]["passed"] is True
        assert report["checks"]["apiKeyCheck"]["passed"] is True
        assert report["checks"]["quotaToday"]["sourceTokens"] == 77

        target_engine = create_engine(target_url)
        with target_engine.begin() as conn:
            created_at = conn.execute(text("SELECT created_at FROM users WHERE id='u-pg'")).scalar()
            assert int(created_at) == _epoch_ms("2026-12-21T00:30:00")
            quota_date = conn.execute(
                text("SELECT date FROM api_key_quotas WHERE id='q-pg'")
            ).scalar()
            assert str(quota_date)[:10] == today.isoformat()
            # 序列已同步，导入后的显式 id 不会被后续自增插入冲突
            new_id = conn.execute(
                text(
                    "INSERT INTO management_audit (created_at, action, target_type) "
                    "VALUES (1, 'after.etl', 'TEST') RETURNING id"
                )
            ).scalar()
            assert int(new_id) > 2
    finally:
        admin_engine.dispose()
        with create_engine(admin_url, isolation_level="AUTOCOMMIT").connect() as conn:
            for name in created:
                conn.execute(text(f'DROP DATABASE IF EXISTS "{name}" WITH (FORCE)'))

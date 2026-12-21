"""WP-6 旧 Java 数据库只读导出、ETL 导入与比对报告。"""

from __future__ import annotations

import base64
import hashlib
import json
import math
import sqlite3
from datetime import UTC, date, datetime, time
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

import bcrypt
from sqlalchemy import BigInteger, Boolean, Float, Integer, create_engine, inspect, text
from sqlalchemy.engine import make_url

from .db import METADATA, Database

EXPORT_FORMAT = "workbuddy-relay-legacy-export"
EXPORT_VERSION = 1
REPORT_FORMAT = "workbuddy-relay-etl-report"

LEGACY_TABLE_ORDER: tuple[str, ...] = (
    "users",
    "models",
    "api_keys",
    "sessions",
    "archived_sessions",
    "api_key_quotas",
    "model_switches",
    "management_audit",
    "operational_events",
    "operational_metrics_daily",
    "relay_policies",
    "relay_scheduling_rules",
    "model_traffic_daily",
    "model_traffic_breakdown_daily",
    "model_traffic_hourly",
    "governance_report_snapshots",
    "governance_archive_objects",
    "calibration_experiments",
    "calibration_experiment_metrics_daily",
    "calibration_experiment_plans",
)
EPHEMERAL_SOURCE_TABLES = {"relay_locks", "relay_rate_limit_events", "schema_migrations"}
DATE_COLUMNS = {
    ("api_key_quotas", "date"),
    ("operational_metrics_daily", "date"),
    ("model_traffic_daily", "date"),
    ("model_traffic_breakdown_daily", "date"),
    ("calibration_experiment_metrics_daily", "date"),
}
DATETIME_COLUMNS: set[tuple[str, str]] = {
    ("users", "created_at"),
    ("users", "last_login_at"),
    ("api_keys", "created_at"),
    ("api_keys", "expires_at"),
    ("api_keys", "last_used_at"),
    ("models", "updated_at"),
    ("models", "rate_limited_until"),
    ("sessions", "created_at"),
    ("sessions", "updated_at"),
    ("sessions", "expires_at"),
    ("archived_sessions", "created_at"),
    ("archived_sessions", "updated_at"),
    ("archived_sessions", "expires_at"),
    ("archived_sessions", "archived_at"),
    ("model_switches", "switch_time"),
    ("management_audit", "created_at"),
    ("operational_events", "occurred_at"),
    ("operational_events", "recorded_at"),
    ("operational_metrics_daily", "last_updated_at"),
    ("relay_policies", "created_at"),
    ("relay_policies", "updated_at"),
    ("relay_scheduling_rules", "created_at"),
    ("relay_scheduling_rules", "updated_at"),
    ("model_traffic_daily", "last_updated_at"),
    ("model_traffic_breakdown_daily", "last_updated_at"),
    ("model_traffic_hourly", "hour_start"),
    ("model_traffic_hourly", "last_updated_at"),
    ("governance_report_snapshots", "generated_at"),
    ("governance_report_snapshots", "created_at"),
    ("governance_report_snapshots", "updated_at"),
    ("governance_archive_objects", "last_verified_at"),
    ("governance_archive_objects", "last_restore_verified_at"),
    ("governance_archive_objects", "lifecycle_expires_at"),
    ("governance_archive_objects", "archived_at"),
    ("governance_archive_objects", "created_at"),
    ("governance_archive_objects", "updated_at"),
    ("calibration_experiments", "created_at"),
    ("calibration_experiments", "started_at"),
    ("calibration_experiments", "ends_at"),
    ("calibration_experiments", "ended_at"),
    ("calibration_experiments", "promoted_at"),
    ("calibration_experiment_metrics_daily", "last_updated_at"),
    ("calibration_experiment_plans", "scheduled_at"),
    ("calibration_experiment_plans", "created_at"),
    ("calibration_experiment_plans", "started_at"),
    ("calibration_experiment_plans", "ended_at"),
    ("calibration_experiment_plans", "updated_at"),
}

DEFAULT_VALUES: dict[tuple[str, str], Any] = {
    ("users", "role"): "USER",
    ("users", "tenant_id"): "default",
    ("users", "enabled"): True,
    ("api_keys", "enabled"): True,
    ("api_keys", "name"): "",
    ("api_keys", "prefix"): "",
    ("api_keys", "rate_limit_rpm"): 0,
    ("models", "enabled"): True,
    ("models", "priority"): "9",
    ("models", "modality"): "text",
    ("models", "input_modalities"): "text",
    ("models", "supported_parameters"): "",
    ("models", "input_cost"): 0.0,
    ("models", "output_cost"): 0.0,
    ("models", "reasoning"): False,
    ("models", "tools"): False,
    ("models", "china_available"): False,
    ("models", "health_score"): 100.0,
    ("models", "updated_at"): 0,
    ("models", "rate_limit_count"): 0,
    ("sessions", "current_model"): "",
    ("sessions", "status"): "active",
    ("sessions", "messages_json"): "[]",
    ("sessions", "message_count"): 0,
    ("sessions", "created_at"): 0,
    ("sessions", "updated_at"): 0,
    ("archived_sessions", "current_model"): "",
    ("archived_sessions", "messages_json"): "[]",
    ("archived_sessions", "message_count"): 0,
    ("archived_sessions", "created_at"): 0,
    ("archived_sessions", "updated_at"): 0,
    ("archived_sessions", "archived_at"): 0,
    ("api_key_quotas", "used_tokens"): 0,
    ("api_key_quotas", "token_limit"): 0,
    ("api_key_quotas", "request_window_used"): 0,
    ("api_key_quotas", "request_window_limit"): 0,
    ("model_switches", "switch_time"): 0,
    ("management_audit", "action"): "",
    ("management_audit", "target_type"): "",
    ("operational_events", "event_type"): "",
    ("operational_events", "status"): "",
    ("operational_events", "details_json"): "{}",
    ("operational_metrics_daily", "entry_requests"): 0,
    ("operational_metrics_daily", "rate_limited"): 0,
    ("operational_metrics_daily", "queue_rejected"): 0,
    ("operational_metrics_daily", "chat_requests"): 0,
    ("operational_metrics_daily", "chat_failures"): 0,
    ("operational_metrics_daily", "upstream_attempts"): 0,
    ("operational_metrics_daily", "upstream_failures"): 0,
    ("operational_metrics_daily", "switches"): 0,
    ("operational_metrics_daily", "cooldowns"): 0,
    ("operational_metrics_daily", "backoffs"): 0,
    ("operational_metrics_daily", "last_updated_at"): 0,
    ("relay_policies", "scope_type"): "",
    ("relay_policies", "scope_id"): "",
    ("relay_policies", "enabled"): True,
    ("relay_policies", "created_at"): 0,
    ("relay_policies", "updated_at"): 0,
    ("relay_scheduling_rules", "base_weight"): 0.0,
    ("relay_scheduling_rules", "canary_percent"): 0,
    ("relay_scheduling_rules", "enabled"): True,
    ("relay_scheduling_rules", "created_at"): 0,
    ("relay_scheduling_rules", "updated_at"): 0,
    ("model_traffic_daily", "attempts"): 0,
    ("model_traffic_daily", "successes"): 0,
    ("model_traffic_daily", "failures"): 0,
    ("model_traffic_daily", "rate_limited"): 0,
    ("model_traffic_daily", "region_blocked"): 0,
    ("model_traffic_daily", "timeouts"): 0,
    ("model_traffic_daily", "total_latency_millis"): 0,
    ("model_traffic_daily", "max_latency_millis"): 0,
    ("model_traffic_daily", "last_updated_at"): 0,
    ("model_traffic_breakdown_daily", "pool"): "text",
    ("model_traffic_breakdown_daily", "request_type"): "STANDARD",
    ("model_traffic_breakdown_daily", "attempts"): 0,
    ("model_traffic_breakdown_daily", "successes"): 0,
    ("model_traffic_breakdown_daily", "failures"): 0,
    ("model_traffic_breakdown_daily", "rate_limited"): 0,
    ("model_traffic_breakdown_daily", "region_blocked"): 0,
    ("model_traffic_breakdown_daily", "timeouts"): 0,
    ("model_traffic_breakdown_daily", "total_latency_millis"): 0,
    ("model_traffic_breakdown_daily", "max_latency_millis"): 0,
    ("model_traffic_breakdown_daily", "last_updated_at"): 0,
    ("model_traffic_hourly", "pool"): "text",
    ("model_traffic_hourly", "request_type"): "STANDARD",
    ("model_traffic_hourly", "hour_start"): 0,
    ("model_traffic_hourly", "attempts"): 0,
    ("model_traffic_hourly", "successes"): 0,
    ("model_traffic_hourly", "failures"): 0,
    ("model_traffic_hourly", "rate_limited"): 0,
    ("model_traffic_hourly", "region_blocked"): 0,
    ("model_traffic_hourly", "timeouts"): 0,
    ("model_traffic_hourly", "total_latency_millis"): 0,
    ("model_traffic_hourly", "max_latency_millis"): 0,
    ("model_traffic_hourly", "prompt_tokens"): 0,
    ("model_traffic_hourly", "completion_tokens"): 0,
    ("model_traffic_hourly", "total_tokens"): 0,
    ("model_traffic_hourly", "usage_samples"): 0,
    ("model_traffic_hourly", "total_cost_usd"): 0.0,
    ("model_traffic_hourly", "latency_le_100"): 0,
    ("model_traffic_hourly", "latency_le_250"): 0,
    ("model_traffic_hourly", "latency_le_500"): 0,
    ("model_traffic_hourly", "latency_le_1000"): 0,
    ("model_traffic_hourly", "latency_le_2000"): 0,
    ("model_traffic_hourly", "latency_le_5000"): 0,
    ("model_traffic_hourly", "latency_le_10000"): 0,
    ("model_traffic_hourly", "latency_le_30000"): 0,
    ("model_traffic_hourly", "latency_le_60000"): 0,
    ("model_traffic_hourly", "latency_gt_60000"): 0,
    ("model_traffic_hourly", "last_updated_at"): 0,
    ("governance_report_snapshots", "trigger_type"): "MANUAL",
    ("governance_report_snapshots", "window_days"): 0,
    ("governance_report_snapshots", "horizon_days"): 0,
    ("governance_report_snapshots", "hourly_days"): 0,
    ("governance_report_snapshots", "hourly_horizon_hours"): 0,
    ("governance_report_snapshots", "dataset_count"): 0,
    ("governance_report_snapshots", "total_rows"): 0,
    ("governance_report_snapshots", "eligible_rows"): 0,
    ("governance_report_snapshots", "archive_status"): "NOT_ARCHIVED",
    ("governance_report_snapshots", "payload_hash"): "",
    ("governance_report_snapshots", "payload_size_bytes"): 0,
    ("governance_report_snapshots", "payload_json"): "",
    ("governance_report_snapshots", "created_at"): 0,
    ("governance_report_snapshots", "updated_at"): 0,
    ("governance_archive_objects", "target"): "",
    ("governance_archive_objects", "location"): "",
    ("governance_archive_objects", "object_key"): "",
    ("governance_archive_objects", "checksum_sha256"): "",
    ("governance_archive_objects", "size_bytes"): 0,
    ("governance_archive_objects", "verification_status"): "UNVERIFIED",
    ("governance_archive_objects", "verification_count"): 0,
    ("governance_archive_objects", "restore_status"): "UNVERIFIED",
    ("governance_archive_objects", "restore_verification_count"): 0,
    ("governance_archive_objects", "lifecycle_policy"): "",
    ("governance_archive_objects", "lifecycle_retention_days"): 0,
    ("governance_archive_objects", "archived_at"): 0,
    ("governance_archive_objects", "created_at"): 0,
    ("governance_archive_objects", "updated_at"): 0,
    ("calibration_experiments", "version"): 0,
    ("calibration_experiments", "mode"): "",
    ("calibration_experiments", "parameter"): "",
    ("calibration_experiments", "candidate_value"): "",
    ("calibration_experiments", "canary_percent"): 0,
    ("calibration_experiments", "duration_minutes"): 0,
    ("calibration_experiments", "min_samples"): 0,
    ("calibration_experiments", "status"): "",
    ("calibration_experiments", "previous_overridden"): False,
    ("calibration_experiments", "notes"): "",
    ("calibration_experiments", "created_at"): 0,
    ("calibration_experiments", "started_at"): 0,
    ("calibration_experiments", "ends_at"): 0,
    ("calibration_experiment_metrics_daily", "variant"): "",
    ("calibration_experiment_metrics_daily", "attempts"): 0,
    ("calibration_experiment_metrics_daily", "successes"): 0,
    ("calibration_experiment_metrics_daily", "failures"): 0,
    ("calibration_experiment_metrics_daily", "rate_limited"): 0,
    ("calibration_experiment_metrics_daily", "total_latency_millis"): 0,
    ("calibration_experiment_metrics_daily", "last_updated_at"): 0,
    ("calibration_experiment_plans", "version"): 0,
    ("calibration_experiment_plans", "mode"): "",
    ("calibration_experiment_plans", "parameter"): "",
    ("calibration_experiment_plans", "candidate_value"): "",
    ("calibration_experiment_plans", "canary_percent"): 0,
    ("calibration_experiment_plans", "duration_minutes"): 0,
    ("calibration_experiment_plans", "min_samples"): 0,
    ("calibration_experiment_plans", "notes"): "",
    ("calibration_experiment_plans", "stop_on_active_alert"): True,
    ("calibration_experiment_plans", "stop_when_min_samples_reached"): False,
    ("calibration_experiment_plans", "scheduled_at"): 0,
    ("calibration_experiment_plans", "enabled"): True,
    ("calibration_experiment_plans", "status"): "",
    ("calibration_experiment_plans", "created_at"): 0,
    ("calibration_experiment_plans", "updated_at"): 0,
}


# --------------------------------------------------------------------- helpers
def _snake_to_camel(name: str) -> str:
    parts = name.split("_")
    return parts[0] + "".join(part[:1].upper() + part[1:] for part in parts[1:])


def _json_safe(value: Any) -> Any:
    if value is None or isinstance(value, (bool, int, str)):
        return value
    if isinstance(value, float):
        return value if math.isfinite(value) else None
    if isinstance(value, (datetime, date, time)):
        return value.isoformat()
    if isinstance(value, (bytes, bytearray, memoryview)):
        return {"__bytes_b64__": base64.b64encode(bytes(value)).decode("ascii")}
    if isinstance(value, dict):
        return {str(key): _json_safe(item) for key, item in value.items()}
    if isinstance(value, (list, tuple)):
        return [_json_safe(item) for item in value]
    return str(value)


def _parse_bool(value: Any) -> bool:
    if isinstance(value, bool):
        return value
    if value is None:
        return False
    if isinstance(value, (int, float)):
        return value != 0
    text_value = str(value).strip().lower()
    return text_value in ("1", "true", "t", "yes", "y", "on")


def _parse_epoch_ms(value: Any, tz: ZoneInfo) -> int | None:
    if value is None:
        return None
    if isinstance(value, bool):
        raise ValueError("timestamp 值不能是布尔值")
    if isinstance(value, datetime):
        current = value
        if current.tzinfo is None:
            current = current.replace(tzinfo=tz)
        return int(current.timestamp() * 1000)
    if isinstance(value, date):
        return int(datetime.combine(value, time.min, tzinfo=tz).timestamp() * 1000)
    if isinstance(value, (int, float)):
        number = float(value)
        if not math.isfinite(number):
            return 0
        if abs(number) < 100_000_000_000:
            number *= 1000
        return int(number)
    text_value = str(value).strip()
    if not text_value:
        return None
    if text_value.startswith("{"):
        parsed = json.loads(text_value)
        if isinstance(parsed, dict) and "__bytes_b64__" in parsed:
            return _parse_epoch_ms(base64.b64decode(parsed["__bytes_b64__"]).decode("utf-8"), tz)
    if text_value.lstrip("-").isdigit():
        return _parse_epoch_ms(int(text_value), tz)
    normalized = text_value.replace(" ", "T", 1)
    if normalized.endswith("Z"):
        normalized = normalized[:-1] + "+00:00"
    try:
        parsed_dt = datetime.fromisoformat(normalized)
    except ValueError:
        for fmt in ("%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M:%S.%f"):
            try:
                parsed_dt = datetime.strptime(text_value, fmt)
                break
            except ValueError:
                continue
        else:
            raise ValueError(f"无法解析时间值: {text_value!r}")
    if parsed_dt.tzinfo is None:
        parsed_dt = parsed_dt.replace(tzinfo=tz)
    else:
        parsed_dt = parsed_dt.astimezone(tz)
    return int(parsed_dt.timestamp() * 1000)


def _parse_date_str(value: Any, tz: ZoneInfo) -> str | None:
    if value is None:
        return None
    if isinstance(value, datetime):
        current = value if value.tzinfo else value.replace(tzinfo=tz)
        return current.astimezone(tz).date().isoformat()
    if isinstance(value, date):
        return value.isoformat()
    if isinstance(value, (int, float)):
        epoch_ms = _parse_epoch_ms(value, tz) or 0
        return datetime.fromtimestamp(epoch_ms / 1000, tz=tz).date().isoformat()
    text_value = str(value).strip()
    if not text_value:
        return None
    if len(text_value) >= 10 and text_value[4] == "-" and text_value[7] == "-":
        try:
            return date.fromisoformat(text_value[:10]).isoformat()
        except ValueError:
            pass
    epoch_ms = _parse_epoch_ms(text_value, tz)
    if epoch_ms is None:
        return None
    return datetime.fromtimestamp(epoch_ms / 1000, tz=tz).date().isoformat()


def _default_for(table_name: str, col: Any, source_row: dict[str, Any]) -> Any:
    key = (table_name, col.name)
    if key in DEFAULT_VALUES:
        return DEFAULT_VALUES[key]
    if table_name == "models" and col.name == "name":
        return str(source_row.get("id") or source_row.get("ID") or "")
    if isinstance(col.type, Boolean):
        return False
    if isinstance(col.type, (Integer, BigInteger)):
        return 0
    if isinstance(col.type, Float):
        return 0.0
    return ""


def _lookup_source(row: dict[str, Any], name: str) -> Any:
    if name in row:
        return row[name]
    camel = _snake_to_camel(name)
    if camel in row:
        return row[camel]
    if name.upper() in row:
        return row[name.upper()]
    return None


def normalize_legacy_row(table_name: str, row: dict[str, Any], tz: ZoneInfo) -> dict[str, Any]:
    table = METADATA.tables[table_name]
    normalized: dict[str, Any] = {}
    for col in table.columns:
        raw = _lookup_source(row, col.name)
        if isinstance(raw, dict) and "__bytes_b64__" in raw:
            raw = base64.b64decode(raw["__bytes_b64__"]).decode("utf-8", errors="replace")
        if (table_name, col.name) in DATE_COLUMNS:
            value = _parse_date_str(raw, tz)
        elif (table_name, col.name) in DATETIME_COLUMNS:
            value = _parse_epoch_ms(raw, tz)
        elif isinstance(col.type, Boolean):
            value = None if raw is None else _parse_bool(raw)
        elif isinstance(col.type, (Integer, BigInteger)):
            if raw is None or raw == "":
                value = None
            else:
                value = int(float(raw)) if isinstance(raw, str) and "." in raw else int(raw)
        elif isinstance(col.type, Float):
            if raw is None or raw == "":
                value = None
            else:
                number = float(raw)
                value = number if math.isfinite(number) else None
        else:
            if raw is None:
                value = None
            elif isinstance(raw, (dict, list)):
                value = json.dumps(raw, ensure_ascii=False, separators=(",", ":"))
            else:
                value = str(raw)
        if value is None and not col.nullable:
            value = _default_for(table_name, col, row)
        if value is None and col.primary_key:
            raise ValueError(f"{table_name}.{col.name} 主键为空")
        normalized[col.name] = value
    return normalized


def normalize_target_row(table_name: str, row: dict[str, Any]) -> dict[str, Any]:
    table = METADATA.tables[table_name]
    normalized: dict[str, Any] = {}
    for col in table.columns:
        raw = row.get(col.name)
        if raw is None:
            normalized[col.name] = None
        elif isinstance(col.type, Boolean):
            normalized[col.name] = _parse_bool(raw)
        elif isinstance(col.type, (Integer, BigInteger)):
            normalized[col.name] = int(raw)
        elif isinstance(col.type, Float):
            normalized[col.name] = float(raw)
        else:
            normalized[col.name] = str(raw)
    return normalized


def _canonical_row(row: dict[str, Any]) -> str:
    return json.dumps(row, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def rows_hash(rows: list[dict[str, Any]]) -> str:
    serialized = sorted(_canonical_row(row) for row in rows)
    digest = hashlib.sha256()
    for line in serialized:
        digest.update(line.encode("utf-8"))
        digest.update(b"\n")
    return digest.hexdigest()


def _file_sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _postgres_url(raw: str) -> str:
    if raw.startswith("jdbc:postgresql://"):
        raw = raw[len("jdbc:") :]
    if raw.startswith("postgres://"):
        return "postgresql+psycopg://" + raw[len("postgres://") :]
    if raw.startswith("postgresql://"):
        return "postgresql+psycopg://" + raw[len("postgresql://") :]
    return raw


def target_sqlalchemy_url(target: str) -> str:
    stripped = target.strip()
    if stripped.startswith("jdbc:postgresql://"):
        return _postgres_url(stripped)
    if stripped.startswith(("postgres://", "postgresql://", "postgresql+psycopg://")):
        return _postgres_url(stripped)
    if stripped.startswith("sqlite:"):
        return stripped
    return "sqlite:///" + Path(stripped).resolve().as_posix()


def _safe_label(source: str) -> str:
    if "://" in source and not source.startswith("sqlite:"):
        try:
            url = make_url(_postgres_url(source))
            return url.render_as_string(hide_password=True)
        except Exception:
            return "postgresql://<redacted>"
    if source.startswith("sqlite:"):
        return source
    return f"sqlite:{Path(source).name}"


# ---------------------------------------------------------------------- export
def _read_sqlite_rows(source_path: Path, table_names: list[str]) -> dict[str, list[dict[str, Any]]]:
    if not source_path.is_file():
        raise FileNotFoundError(f"旧数据库文件不存在: {source_path}")
    uri = source_path.resolve().as_uri() + "?mode=ro"
    conn = sqlite3.connect(uri, uri=True, timeout=10)
    conn.row_factory = sqlite3.Row
    result: dict[str, list[dict[str, Any]]] = {}
    try:
        existing = {
            str(row[0]).lower(): str(row[0])
            for row in conn.execute(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'"
            )
        }
        for table in table_names:
            actual = existing.get(table.lower())
            if actual is None:
                result[table] = []
                continue
            rows = [dict(row) for row in conn.execute(f'SELECT * FROM "{actual}"')]
            result[table] = rows
    finally:
        conn.close()
    return result


def _read_postgres_rows(source: str, table_names: list[str]) -> dict[str, list[dict[str, Any]]]:
    engine = create_engine(_postgres_url(source), pool_pre_ping=True)
    result: dict[str, list[dict[str, Any]]] = {}
    try:
        with engine.connect() as conn:
            transaction = conn.begin()
            try:
                conn.execute(text("SET TRANSACTION READ ONLY"))
                existing = {
                    str(name).lower(): str(name) for name in inspect(conn).get_table_names()
                }
                for table in table_names:
                    actual = existing.get(table.lower())
                    if actual is None:
                        continue
                    rows = conn.execute(text(f'SELECT * FROM "{actual}"')).mappings().all()
                    result[table] = [dict(row) for row in rows]
            finally:
                transaction.rollback()
    finally:
        engine.dispose()
    return result


def export_legacy(
    source: str,
    output_dir: Path | str,
    *,
    timezone_name: str = "Asia/Shanghai",
) -> dict[str, Any]:
    tz = ZoneInfo(timezone_name)
    output = Path(output_dir)
    data_dir = output / "data"
    data_dir.mkdir(parents=True, exist_ok=True)
    source_text = source.strip()
    if not source_text:
        raise ValueError("source 不能为空")
    is_postgres = source_text.startswith(
        ("postgres://", "postgresql://", "postgresql+psycopg://", "jdbc:postgresql://")
    )
    sqlite_path: Path | None = None
    if is_postgres:
        raw_rows = _read_postgres_rows(source_text, list(LEGACY_TABLE_ORDER))
        source_kind = "postgresql"
    else:
        if source_text.startswith("sqlite:"):
            raw_path = (
                source_text[len("sqlite:///") :]
                if source_text.startswith("sqlite:///")
                else source_text[7:]
            )
            sqlite_path = Path(raw_path)
        else:
            sqlite_path = Path(source_text)
        raw_rows = _read_sqlite_rows(sqlite_path, list(LEGACY_TABLE_ORDER))
        source_kind = "sqlite"

    if is_postgres:
        source_tables = set(raw_rows.keys())
    else:
        assert sqlite_path is not None
        conn = sqlite3.connect(sqlite_path.resolve().as_uri() + "?mode=ro", uri=True)
        try:
            source_tables = {
                str(row[0])
                for row in conn.execute(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'"
                )
            }
        finally:
            conn.close()
    lower_known = {name.lower() for name in LEGACY_TABLE_ORDER}
    ignored_source_tables = sorted(
        name for name in source_tables if name.lower() not in lower_known
    )

    lower_source_tables = {name.lower() for name in source_tables}
    manifest_tables: dict[str, dict[str, Any]] = {}
    for table in LEGACY_TABLE_ORDER:
        rows = raw_rows.get(table, [])
        present = table.lower() in lower_source_tables
        safe_rows = [_json_safe(dict(row)) for row in rows]
        safe_rows.sort(key=_canonical_row)
        file_rel = f"data/{table}.jsonl" if present else None
        file_hash: str | None = None
        raw_hash: str | None = None
        normalized_hash: str | None = None
        if present:
            content = "".join(
                json.dumps(row, ensure_ascii=False, sort_keys=True, separators=(",", ":")) + "\n"
                for row in safe_rows
            ).encode("utf-8")
            file_path = data_dir / f"{table}.jsonl"
            file_path.write_bytes(content)
            file_hash = hashlib.sha256(content).hexdigest()
            raw_hash = rows_hash(safe_rows)
            normalized = [normalize_legacy_row(table, row, tz) for row in safe_rows]
            normalized_hash = rows_hash(normalized)
        manifest_tables[table] = {
            "present": present,
            "rowCount": len(safe_rows),
            "columns": sorted(safe_rows[0].keys()) if safe_rows else [],
            "file": file_rel,
            "fileSha256": file_hash,
            "rawSha256": raw_hash,
            "normalizedSha256": normalized_hash,
        }
    manifest = {
        "format": EXPORT_FORMAT,
        "formatVersion": EXPORT_VERSION,
        "exportedAt": datetime.now(UTC).isoformat(timespec="seconds"),
        "source": {"kind": source_kind, "label": _safe_label(source_text)},
        "businessTimezone": timezone_name,
        "tables": manifest_tables,
        "ignoredSourceTables": ignored_source_tables,
    }
    (output / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    return manifest


# ---------------------------------------------------------------------- import
def load_export(export_dir: Path | str) -> tuple[dict[str, Any], dict[str, list[dict[str, Any]]]]:
    directory = Path(export_dir)
    manifest_path = directory / "manifest.json"
    if not manifest_path.is_file():
        raise FileNotFoundError(f"导出清单不存在: {manifest_path}")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    if manifest.get("format") != EXPORT_FORMAT:
        raise ValueError("导出清单格式不匹配")
    if int(manifest.get("formatVersion") or 0) != EXPORT_VERSION:
        raise ValueError("导出清单版本不受支持")
    rows_by_table: dict[str, list[dict[str, Any]]] = {}
    for table in LEGACY_TABLE_ORDER:
        meta = manifest.get("tables", {}).get(table) or {}
        if not meta.get("present"):
            rows_by_table[table] = []
            continue
        rel = meta.get("file")
        if not rel:
            raise ValueError(f"{table} 缺少导出文件路径")
        file_path = directory / rel
        if not file_path.is_file():
            raise FileNotFoundError(f"{table} 导出文件不存在: {file_path}")
        if _file_sha256(file_path) != meta.get("fileSha256"):
            raise ValueError(f"{table} 导出文件校验和不匹配")
        rows = []
        for line in file_path.read_text(encoding="utf-8").splitlines():
            if line.strip():
                rows.append(json.loads(line))
        if len(rows) != int(meta.get("rowCount") or 0):
            raise ValueError(f"{table} 导出行数与清单不一致")
        rows_by_table[table] = rows
    return manifest, rows_by_table


def _target_existing_tables(url: str) -> dict[str, int]:
    if url.startswith("sqlite:"):
        raw_path = url[len("sqlite:///") :] if url.startswith("sqlite:///") else ""
        if not raw_path or raw_path == ":memory:":
            return {}
        path = Path(raw_path)
        if not path.is_file():
            return {}
    engine = create_engine(url)
    counts: dict[str, int] = {}
    try:
        existing = set(inspect(engine).get_table_names())
        with engine.connect() as conn:
            for table in LEGACY_TABLE_ORDER:
                if table in existing:
                    counts[table] = int(
                        conn.execute(text(f'SELECT COUNT(*) FROM "{table}"')).scalar() or 0
                    )
    finally:
        engine.dispose()
    return counts


def _verify_import(
    database: Database,
    manifest: dict[str, Any],
    normalized_rows: dict[str, list[dict[str, Any]]],
    *,
    login_check: tuple[str, str] | None,
    api_key_check: str | None,
    tz: ZoneInfo,
) -> dict[str, Any]:
    table_reports = []
    all_rows_match = True
    all_hashes_match = True
    with database.engine.connect() as conn:
        for table in LEGACY_TABLE_ORDER:
            meta = manifest.get("tables", {}).get(table) or {}
            if not meta.get("present"):
                table_reports.append(
                    {
                        "table": table,
                        "status": "absent_in_source",
                        "sourceRows": 0,
                        "targetRows": 0,
                        "rowsMatch": True,
                        "hashMatch": True,
                    }
                )
                continue
            target_raw = conn.execute(METADATA.tables[table].select()).mappings().all()
            target_rows = [normalize_target_row(table, dict(row)) for row in target_raw]
            source_rows = normalized_rows[table]
            source_hash = rows_hash(source_rows)
            target_hash = rows_hash(target_rows)
            rows_match = len(source_rows) == len(target_rows)
            hash_match = source_hash == target_hash == meta.get("normalizedSha256")
            all_rows_match = all_rows_match and rows_match
            all_hashes_match = all_hashes_match and hash_match
            table_reports.append(
                {
                    "table": table,
                    "status": "imported",
                    "sourceRows": len(source_rows),
                    "targetRows": len(target_rows),
                    "rowsMatch": rows_match,
                    "hashMatch": hash_match,
                    "sourceHash": source_hash,
                    "targetHash": target_hash,
                }
            )

        users = normalized_rows.get("users", [])
        api_keys = normalized_rows.get("api_keys", [])
        archived_sessions = normalized_rows.get("archived_sessions", [])

        login_report: dict[str, Any] = {"performed": False, "passed": False}
        if login_check is not None:
            username, password = login_check
            row = (
                conn.execute(
                    text(
                        "SELECT id, username, password_hash, enabled FROM users "
                        "WHERE lower(username)=lower(:u)"
                    ),
                    {"u": username.strip()},
                )
                .mappings()
                .first()
            )
            passed = False
            if row and row["enabled"]:
                try:
                    passed = bcrypt.checkpw(
                        password.encode("utf-8"), str(row["password_hash"]).encode("utf-8")
                    )
                except ValueError:
                    passed = False
            login_report = {
                "performed": True,
                "passed": passed,
                "username": username,
                "method": "bcrypt_checkpw",
            }
        elif users:
            sample = next((item for item in users if item.get("role") == "ADMIN"), users[0])
            row = (
                conn.execute(
                    text("SELECT password_hash FROM users WHERE id=:i"), {"i": sample["id"]}
                )
                .mappings()
                .first()
            )
            hash_preserved = bool(row and row["password_hash"] == sample["password_hash"])
            valid_bcrypt = False
            if hash_preserved:
                try:
                    bcrypt.checkpw(b"__etl_probe__", str(row["password_hash"]).encode("utf-8"))
                    valid_bcrypt = True
                except ValueError:
                    valid_bcrypt = False
            login_report = {
                "performed": False,
                "passed": hash_preserved and valid_bcrypt,
                "username": sample["username"],
                "method": "hash_preserved_and_bcrypt_format",
            }

        api_key_report: dict[str, Any] = {"performed": False, "passed": False}
        if api_key_check:
            digest = hashlib.sha256(api_key_check.encode("utf-8")).hexdigest()
            row = (
                conn.execute(
                    text(
                        "SELECT k.id, k.enabled, k.user_id, u.enabled AS user_enabled "
                        "FROM api_keys k JOIN users u ON u.id = k.user_id WHERE k.key_hash=:h"
                    ),
                    {"h": digest},
                )
                .mappings()
                .first()
            )
            api_key_report = {
                "performed": True,
                "passed": bool(row and row["enabled"] and row["user_enabled"]),
                "apiKeyId": row["id"] if row else None,
                "method": "sha256_lookup_and_enabled",
            }
        elif api_keys:
            sample = api_keys[0]
            row = (
                conn.execute(text("SELECT key_hash FROM api_keys WHERE id=:i"), {"i": sample["id"]})
                .mappings()
                .first()
            )
            api_key_report = {
                "performed": False,
                "passed": bool(row and row["key_hash"] == sample["key_hash"]),
                "apiKeyId": sample["id"],
                "method": "hash_preserved",
            }

        archived_report: dict[str, Any] = {
            "sampleId": None,
            "readable": False,
            "restoreEligible": False,
        }
        if archived_sessions:
            sample = archived_sessions[0]
            row = (
                conn.execute(
                    text("SELECT id, messages_json FROM archived_sessions WHERE id=:i"),
                    {"i": sample["id"]},
                )
                .mappings()
                .first()
            )
            active = conn.execute(
                text("SELECT id FROM sessions WHERE id=:i"), {"i": sample["id"]}
            ).first()
            readable = False
            if row is not None and row["messages_json"] == sample["messages_json"]:
                try:
                    readable = isinstance(json.loads(row["messages_json"] or "[]"), list)
                except ValueError:
                    readable = False
            archived_report = {
                "sampleId": sample["id"],
                "readable": readable,
                "restoreEligible": readable and active is None,
            }

        audit_source = normalized_rows.get("management_audit", [])
        audit_target_count = int(
            conn.execute(text("SELECT COUNT(*) FROM management_audit")).scalar() or 0
        )
        audit_source_ids = sorted(
            int(row["id"]) for row in audit_source if row.get("id") is not None
        )
        audit_target_ids = [
            int(row[0])
            for row in conn.execute(
                text("SELECT id FROM management_audit ORDER BY id DESC LIMIT 20")
            )
        ]
        expected_audit_page = list(reversed(audit_source_ids[-20:]))
        audit_page_match = (
            audit_source_ids[-20:] == list(reversed(audit_target_ids))
            if audit_target_ids
            else not audit_source_ids
        )
        switch_source = normalized_rows.get("model_switches", [])
        switch_target_count = int(
            conn.execute(text("SELECT COUNT(*) FROM model_switches")).scalar() or 0
        )
        switch_source_ids = sorted(
            int(row["id"]) for row in switch_source if row.get("id") is not None
        )
        switch_target_ids = [
            int(row[0])
            for row in conn.execute(text("SELECT id FROM model_switches ORDER BY id DESC LIMIT 20"))
        ]
        switch_page_match = (
            switch_source_ids[-20:] == list(reversed(switch_target_ids))
            if switch_target_ids
            else not switch_source_ids
        )
        audit_report = {
            "sourceTotal": len(audit_source),
            "targetTotal": audit_target_count,
            "match": len(audit_source) == audit_target_count and audit_page_match,
            "samplePageMatch": audit_page_match,
            "samplePageCount": len(expected_audit_page),
        }
        switch_report = {
            "sourceTotal": len(switch_source),
            "targetTotal": switch_target_count,
            "match": len(switch_source) == switch_target_count and switch_page_match,
            "samplePageMatch": switch_page_match,
            "samplePageCount": len(switch_target_ids),
        }

        today = datetime.now(tz).date().isoformat()
        quota_source = [
            row for row in normalized_rows.get("api_key_quotas", []) if row.get("date") == today
        ]
        quota_target_raw = (
            conn.execute(
                text("SELECT * FROM api_key_quotas WHERE date = :d"),
                {"d": today},
            )
            .mappings()
            .all()
        )
        quota_target = [
            normalize_target_row("api_key_quotas", dict(row)) for row in quota_target_raw
        ]
        quota_source_hash = rows_hash(quota_source)
        quota_target_hash = rows_hash(quota_target)
        quota_report = {
            "date": today,
            "sourceRows": len(quota_source),
            "targetRows": len(quota_target),
            "sourceTokens": sum(int(row.get("used_tokens") or 0) for row in quota_source),
            "targetTokens": sum(int(row.get("used_tokens") or 0) for row in quota_target),
            "rowsMatch": len(quota_source) == len(quota_target),
            "hashMatch": quota_source_hash == quota_target_hash,
            "match": (
                len(quota_source) == len(quota_target) and quota_source_hash == quota_target_hash
            ),
        }

    passed = (
        all_rows_match
        and all_hashes_match
        and login_report["passed"]
        and api_key_report["passed"]
        and (
            archived_report["readable"] and archived_report["restoreEligible"]
            if archived_sessions
            else True
        )
        and audit_report["match"]
        and switch_report["match"]
        and quota_report["match"]
    )
    return {
        "tables": table_reports,
        "checks": {
            "rowCountsMatch": all_rows_match,
            "rowHashesMatch": all_hashes_match,
            "loginCheck": login_report,
            "apiKeyCheck": api_key_report,
            "archivedSessionCheck": archived_report,
            "auditPagination": audit_report,
            "switchPagination": switch_report,
            "quotaToday": quota_report,
        },
        "passed": passed,
    }


def _relocate_snapshot_files(
    database: Database,
    normalized_rows: dict[str, list[dict[str, Any]]],
    source_dir: Path,
    target_dir: Path,
) -> dict[str, Any]:
    objects = normalized_rows.get("governance_archive_objects", [])
    target_dir.mkdir(parents=True, exist_ok=True)
    results = []
    copied = verified = failed = 0
    for obj in objects:
        if str(obj.get("target") or "").upper() != "LOCAL":
            continue
        location = str(obj.get("location") or "")
        object_key = str(obj.get("object_key") or "")
        filename = (
            Path(location.replace("\\", "/")).name or Path(object_key.replace("\\", "/")).name
        )
        if not filename:
            failed += 1
            results.append({"id": obj.get("id"), "status": "MISSING_FILENAME"})
            continue
        source_file = source_dir / filename
        if not source_file.is_file():
            failed += 1
            results.append({"id": obj.get("id"), "status": "SOURCE_MISSING", "file": filename})
            continue
        data = source_file.read_bytes()
        digest = hashlib.sha256(data).hexdigest()
        if digest != str(obj.get("checksum_sha256") or "") or len(data) != int(
            obj.get("size_bytes") or 0
        ):
            failed += 1
            results.append({"id": obj.get("id"), "status": "CHECKSUM_MISMATCH", "file": filename})
            continue
        destination = target_dir / filename
        destination.write_bytes(data)
        with database.engine.begin() as conn:
            conn.execute(
                text("UPDATE governance_archive_objects SET location=:l WHERE id=:i"),
                {"l": str(destination.resolve()), "i": obj.get("id")},
            )
        copied += 1
        verified += 1
        results.append(
            {
                "id": obj.get("id"),
                "status": "COPIED_AND_VERIFIED",
                "file": filename,
            }
        )
    return {
        "copied": copied,
        "verified": verified,
        "failed": failed,
        "objects": results,
    }


def import_legacy(
    export_dir: Path | str,
    target: str,
    *,
    dry_run: bool = False,
    replace_existing: bool = False,
    login_check: tuple[str, str] | None = None,
    api_key_check: str | None = None,
    snapshot_files_source: Path | str | None = None,
    snapshot_files_target: Path | str | None = None,
    timezone_name: str | None = None,
) -> dict[str, Any]:
    manifest, raw_rows = load_export(export_dir)
    tz_name = timezone_name or str(manifest.get("businessTimezone") or "Asia/Shanghai")
    tz = ZoneInfo(tz_name)
    normalized_rows: dict[str, list[dict[str, Any]]] = {}
    for table in LEGACY_TABLE_ORDER:
        meta = manifest.get("tables", {}).get(table) or {}
        if not meta.get("present"):
            normalized_rows[table] = []
            continue
        rows = [normalize_legacy_row(table, row, tz) for row in raw_rows.get(table, [])]
        if meta.get("normalizedSha256") and rows_hash(rows) != meta["normalizedSha256"]:
            raise ValueError(f"{table} 规范化哈希与导出清单不一致")
        normalized_rows[table] = rows

    url = target_sqlalchemy_url(target)
    if url.startswith("sqlite:///"):
        raw_path = url[len("sqlite:///") :]
        if raw_path and raw_path != ":memory:":
            Path(raw_path).parent.mkdir(parents=True, exist_ok=True)
    existing_counts = _target_existing_tables(url)
    conflicts = [table for table, count in existing_counts.items() if count > 0]
    if conflicts and not replace_existing:
        raise RuntimeError(
            "目标库已有数据，拒绝覆盖（核对无误后使用 --replace-existing）: " + ", ".join(conflicts)
        )
    planned = {
        table: len(normalized_rows[table])
        for table in LEGACY_TABLE_ORDER
        if (manifest.get("tables", {}).get(table) or {}).get("present")
    }
    report: dict[str, Any] = {
        "format": REPORT_FORMAT,
        "formatVersion": 1,
        "generatedAt": datetime.now(UTC).isoformat(timespec="seconds"),
        "dryRun": dry_run,
        "source": manifest.get("source"),
        "target": {
            "kind": "sqlite" if url.startswith("sqlite:") else "postgresql",
            "label": _safe_label(target),
        },
        "businessTimezone": tz_name,
        "plannedRows": planned,
        "replaceExisting": replace_existing,
    }
    if dry_run:
        report.update(
            {
                "executed": False,
                "tables": [
                    {
                        "table": table,
                        "status": "planned" if table in planned else "absent_in_source",
                        "sourceRows": len(normalized_rows[table]),
                        "targetRows": existing_counts.get(table, 0),
                        "rowsMatch": True,
                        "hashMatch": True,
                    }
                    for table in LEGACY_TABLE_ORDER
                ],
                "passed": True,
            }
        )
        return report

    database = Database(url)
    try:
        database.migrate()
        with database.engine.begin() as conn:
            if replace_existing:
                for table in reversed(LEGACY_TABLE_ORDER):
                    if table in existing_counts:
                        conn.execute(text(f'DELETE FROM "{table}"'))
        for table in LEGACY_TABLE_ORDER:
            rows = normalized_rows[table]
            if not rows:
                continue
            table_obj = METADATA.tables[table]
            with database.engine.begin() as conn:
                for start in range(0, len(rows), 500):
                    conn.execute(table_obj.insert(), rows[start : start + 500])
        if database.engine.dialect.name == "postgresql":
            with database.engine.begin() as conn:
                for table in ("management_audit", "model_switches", "operational_events"):
                    conn.execute(
                        text(
                            f"SELECT setval(pg_get_serial_sequence('{table}', 'id'), "
                            f'COALESCE((SELECT MAX(id) FROM "{table}"), 1), '
                            f'EXISTS(SELECT 1 FROM "{table}"))'
                        )
                    )
        verification = _verify_import(
            database,
            manifest,
            normalized_rows,
            login_check=login_check,
            api_key_check=api_key_check,
            tz=tz,
        )
        report.update(verification)
        report["executed"] = True
        if snapshot_files_source and snapshot_files_target:
            relocation = _relocate_snapshot_files(
                database,
                normalized_rows,
                Path(snapshot_files_source),
                Path(snapshot_files_target),
            )
            report["snapshotFiles"] = relocation
            report["checks"]["snapshotFiles"] = relocation
            if relocation["failed"] > 0:
                report["passed"] = False
            report["postRelocationNote"] = (
                "LOCAL 归档对象的 location 已重写为新目录绝对路径；内容哈希核对在迁移前完成"
            )
    finally:
        database.dispose()
    return report

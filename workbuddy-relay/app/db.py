from __future__ import annotations

import time
from typing import Any

from sqlalchemy import (
    BigInteger,
    Boolean,
    Column,
    Float,
    Index,
    Integer,
    MetaData,
    String,
    Table,
    Text,
    UniqueConstraint,
    create_engine,
    event,
    inspect,
    select,
    text,
)
from sqlalchemy.engine import Connection, Engine


def utc_now_ms() -> int:
    return int(time.time() * 1000)


class MigrationConflictError(RuntimeError):
    pass


METADATA = MetaData()

SCHEMA_MIGRATIONS = Table(
    "schema_migrations",
    METADATA,
    Column("version", String(64), primary_key=True),
    Column("applied_at", BigInteger, nullable=False),
)

USERS = Table(
    "users",
    METADATA,
    Column("id", String(64), primary_key=True),
    Column("username", String(64), nullable=False, unique=True),
    Column("email", String(254), nullable=False, unique=True),
    Column("password_hash", String(128), nullable=False),
    Column("role", String(32), nullable=False),
    Column("tenant_id", String(128), nullable=False, default="default"),
    Column("enabled", Boolean, nullable=False, default=True),
    Column("created_at", BigInteger, nullable=False),
    Column("last_login_at", BigInteger, nullable=True),
)

API_KEYS = Table(
    "api_keys",
    METADATA,
    Column("id", String(64), primary_key=True),
    Column("user_id", String(64), nullable=False),
    Column("name", String(128), nullable=False),
    Column("prefix", String(16), nullable=False),
    Column("key_hash", String(128), nullable=False, unique=True),
    Column("enabled", Boolean, nullable=False, default=True),
    Column("expires_at", BigInteger, nullable=True),
    Column("last_used_at", BigInteger, nullable=True),
    Column("rate_limit_rpm", Integer, nullable=False, default=0),
    Column("monthly_quota", Integer, nullable=True),
    Column("used_quota", Integer, nullable=True),
    Column("created_at", BigInteger, nullable=False),
    Index("idx_api_keys_user", "user_id"),
)

MODELS = Table(
    "models",
    METADATA,
    Column("id", String(128), primary_key=True),
    Column("name", String(256), nullable=False),
    Column("context_length", BigInteger, nullable=True),
    Column("input_cost", Float, nullable=False, default=0.0),
    Column("output_cost", Float, nullable=False, default=0.0),
    Column("reasoning", Boolean, nullable=False, default=False),
    Column("tools", Boolean, nullable=False, default=False),
    Column("modality", String(64), nullable=False, default="text"),
    Column("category", String(64), nullable=True),
    Column("description", String(1024), nullable=True),
    Column("input_modalities", String(2048), nullable=False, default="text"),
    Column("supported_parameters", String(2048), nullable=False, default=""),
    Column("enabled", Boolean, nullable=False, default=True),
    Column("priority", String(16), nullable=False, default="9"),
    Column("tier", String(16), nullable=True),
    Column("health_score", Float, nullable=False, default=100.0),
    Column("china_available", Boolean, nullable=False, default=False),
    Column("updated_at", BigInteger, nullable=False),
    Column("rate_limited_until", BigInteger, nullable=True),
    Column("rate_limit_count", Integer, nullable=True, default=0),
    Column("last_probed_at", BigInteger, nullable=True),
)

SESSIONS = Table(
    "sessions",
    METADATA,
    Column("id", String(64), primary_key=True),
    Column("user_id", String(64), nullable=False),
    Column("api_key_id", String(64), nullable=True),
    Column("title", String(256), nullable=True),
    Column("current_model", String(128), nullable=False, default=""),
    Column("status", String(32), nullable=False, default="active"),
    Column("messages_json", Text, nullable=False, default="[]"),
    Column("message_count", Integer, nullable=False, default=0),
    Column("created_at", BigInteger, nullable=False),
    Column("updated_at", BigInteger, nullable=False),
    Column("expires_at", BigInteger, nullable=True),
    Index("idx_sessions_user", "user_id"),
)

ARCHIVED_SESSIONS = Table(
    "archived_sessions",
    METADATA,
    Column("id", String(64), primary_key=True),
    Column("user_id", String(64), nullable=False),
    Column("api_key_id", String(64), nullable=True),
    Column("title", String(256), nullable=True),
    Column("current_model", String(128), nullable=False, default=""),
    Column("messages_json", Text, nullable=False, default="[]"),
    Column("message_count", Integer, nullable=False, default=0),
    Column("created_at", BigInteger, nullable=False),
    Column("updated_at", BigInteger, nullable=False),
    Column("expires_at", BigInteger, nullable=True),
    Column("archived_at", BigInteger, nullable=False),
    Index("idx_archived_sessions_user", "user_id"),
    Index("idx_archived_sessions_expires", "expires_at"),
    Index("idx_archived_sessions_archived_at", "archived_at"),
)

API_KEY_QUOTAS = Table(
    "api_key_quotas",
    METADATA,
    Column("id", String(256), primary_key=True),
    Column("api_key_id", String(64), nullable=False),
    Column("date", String(10), nullable=False),
    Column("model_id", String(128), nullable=False),
    Column("token_limit", Integer, nullable=False),
    Column("used_tokens", Integer, nullable=False, default=0),
    Column("request_window_limit", Integer, nullable=False, default=0),
    Column("request_window_used", Integer, nullable=False, default=0),
    UniqueConstraint("api_key_id", "model_id", "date", name="ux_api_key_quotas_key_model_date"),
    Index("idx_quotas_key", "api_key_id"),
    Index("idx_quotas_date", "date"),
)

MODEL_SWITCHES = Table(
    "model_switches",
    METADATA,
    Column("id", Integer, primary_key=True, autoincrement=True),
    Column("switch_time", BigInteger, nullable=False),
    Column("session_id", String(128), nullable=True),
    Column("from_model", String(128), nullable=True),
    Column("to_model", String(128), nullable=True),
    Column("reason", String(64), nullable=True),
    Column("status", String(32), nullable=True),
    Column("user_id", String(64), nullable=True),
    Column("api_key_id", String(64), nullable=True),
    Column("upstream_status", Integer, nullable=True),
    Column("error_type", String(64), nullable=True),
    Column("error_message", String(512), nullable=True),
    Column("backoff_millis", BigInteger, nullable=True),
    Column("retry_count", BigInteger, nullable=True),
    Index("idx_model_switches_time", "switch_time"),
    Index("idx_model_switches_user", "user_id"),
)

MANAGEMENT_AUDIT = Table(
    "management_audit",
    METADATA,
    Column("id", Integer, primary_key=True, autoincrement=True),
    Column("created_at", BigInteger, nullable=False),
    Column("actor_user_id", String(64), nullable=True),
    Column("actor_api_key_id", String(64), nullable=True),
    Column("action", String(64), nullable=False),
    Column("target_type", String(32), nullable=False),
    Column("target_id", String(128), nullable=True),
    Column("detail_json", Text, nullable=True),
    Index("idx_management_audit_time", "created_at"),
    Index("idx_management_audit_actor", "actor_user_id"),
    Index("idx_management_audit_action", "action"),
    Index("idx_management_audit_target", "target_type", "target_id"),
)

RELAY_LOCKS = Table(
    "relay_locks",
    METADATA,
    Column("lock_key", String(191), primary_key=True),
    Column("owner_id", String(191), nullable=False),
    Column("expires_at", BigInteger, nullable=False),
    Index("idx_relay_locks_expires", "expires_at"),
)

RELAY_RATE_LIMIT_EVENTS = Table(
    "relay_rate_limit_events",
    METADATA,
    Column("event_id", String(64), primary_key=True),
    Column("bucket_key", String(191), nullable=False),
    Column("event_time", BigInteger, nullable=False),
    Index("idx_relay_rate_limit_bucket_time", "bucket_key", "event_time"),
)

OPERATIONAL_EVENTS = Table(
    "operational_events",
    METADATA,
    Column("id", Integer, primary_key=True, autoincrement=True),
    Column("event_type", String(32), nullable=False),
    Column("status", String(32), nullable=False),
    Column("source", String(128), nullable=True),
    Column("details_json", Text, nullable=False, default="{}"),
    Column("occurred_at", BigInteger, nullable=False),
    Column("recorded_at", BigInteger, nullable=False),
    Index("idx_operational_events_time", "occurred_at"),
    Index("idx_operational_events_type_time", "event_type", "occurred_at"),
)

OPERATIONAL_METRICS_DAILY = Table(
    "operational_metrics_daily",
    METADATA,
    Column("id", String(128), primary_key=True),
    Column("date", String(10), nullable=False, unique=True),
    Column("entry_requests", BigInteger, nullable=False, default=0),
    Column("rate_limited", BigInteger, nullable=False, default=0),
    Column("queue_rejected", BigInteger, nullable=False, default=0),
    Column("chat_requests", BigInteger, nullable=False, default=0),
    Column("chat_failures", BigInteger, nullable=False, default=0),
    Column("upstream_attempts", BigInteger, nullable=False, default=0),
    Column("upstream_failures", BigInteger, nullable=False, default=0),
    Column("switches", BigInteger, nullable=False, default=0),
    Column("cooldowns", BigInteger, nullable=False, default=0),
    Column("backoffs", BigInteger, nullable=False, default=0),
    Column("last_updated_at", BigInteger, nullable=False),
    Index("idx_operational_metrics_date", "date"),
)

RELAY_POLICIES = Table(
    "relay_policies",
    METADATA,
    Column("id", String(191), primary_key=True),
    Column("scope_type", String(16), nullable=False),
    Column("scope_id", String(128), nullable=False),
    Column("daily_token_limit", Integer, nullable=True),
    Column("request_window_limit", Integer, nullable=True),
    Column("scheduling_priority_limit", Integer, nullable=True),
    Column("scheduling_weight", Float, nullable=True),
    Column("enabled", Boolean, nullable=False, default=True),
    Column("created_at", BigInteger, nullable=False),
    Column("updated_at", BigInteger, nullable=False),
    UniqueConstraint("scope_type", "scope_id", name="ux_relay_policies_scope"),
    Index("idx_relay_policies_scope", "scope_type", "scope_id"),
)

RELAY_SCHEDULING_RULES = Table(
    "relay_scheduling_rules",
    METADATA,
    Column("name", String(64), primary_key=True),
    Column("base_weight", Float, nullable=False),
    Column("canary_weight", Float, nullable=True),
    Column("canary_percent", Integer, nullable=False, default=0),
    Column("enabled", Boolean, nullable=False, default=True),
    Column("description", String(255), nullable=True),
    Column("created_at", BigInteger, nullable=False),
    Column("updated_at", BigInteger, nullable=False),
    Index("idx_relay_scheduling_rules_enabled", "enabled"),
)

MODEL_TRAFFIC_DAILY = Table(
    "model_traffic_daily",
    METADATA,
    Column("id", String(191), primary_key=True),
    Column("model_id", String(128), nullable=False),
    Column("date", String(10), nullable=False),
    Column("attempts", BigInteger, nullable=False, default=0),
    Column("successes", BigInteger, nullable=False, default=0),
    Column("failures", BigInteger, nullable=False, default=0),
    Column("rate_limited", BigInteger, nullable=False, default=0),
    Column("region_blocked", BigInteger, nullable=False, default=0),
    Column("timeouts", BigInteger, nullable=False, default=0),
    Column("total_latency_millis", BigInteger, nullable=False, default=0),
    Column("max_latency_millis", BigInteger, nullable=False, default=0),
    Column("last_updated_at", BigInteger, nullable=False),
    Index("idx_model_traffic_daily_date", "date"),
    Index("idx_model_traffic_daily_model", "model_id"),
)

MODEL_TRAFFIC_BREAKDOWN_DAILY = Table(
    "model_traffic_breakdown_daily",
    METADATA,
    Column("id", String(191), primary_key=True),
    Column("model_id", String(128), nullable=False),
    Column("pool", String(32), nullable=False, default="text"),
    Column("request_type", String(32), nullable=False, default="STANDARD"),
    Column("date", String(10), nullable=False),
    Column("attempts", BigInteger, nullable=False, default=0),
    Column("successes", BigInteger, nullable=False, default=0),
    Column("failures", BigInteger, nullable=False, default=0),
    Column("rate_limited", BigInteger, nullable=False, default=0),
    Column("region_blocked", BigInteger, nullable=False, default=0),
    Column("timeouts", BigInteger, nullable=False, default=0),
    Column("total_latency_millis", BigInteger, nullable=False, default=0),
    Column("max_latency_millis", BigInteger, nullable=False, default=0),
    Column("last_updated_at", BigInteger, nullable=False),
    Index("idx_traffic_breakdown_date", "date"),
)

MODEL_TRAFFIC_HOURLY = Table(
    "model_traffic_hourly",
    METADATA,
    Column("id", String(191), primary_key=True),
    Column("model_id", String(128), nullable=False),
    Column("pool", String(32), nullable=False, default="text"),
    Column("request_type", String(32), nullable=False, default="STANDARD"),
    Column("hour_start", BigInteger, nullable=False),
    Column("attempts", BigInteger, nullable=False, default=0),
    Column("successes", BigInteger, nullable=False, default=0),
    Column("failures", BigInteger, nullable=False, default=0),
    Column("rate_limited", BigInteger, nullable=False, default=0),
    Column("region_blocked", BigInteger, nullable=False, default=0),
    Column("timeouts", BigInteger, nullable=False, default=0),
    Column("total_latency_millis", BigInteger, nullable=False, default=0),
    Column("max_latency_millis", BigInteger, nullable=False, default=0),
    Column("prompt_tokens", BigInteger, nullable=False, default=0),
    Column("completion_tokens", BigInteger, nullable=False, default=0),
    Column("total_tokens", BigInteger, nullable=False, default=0),
    Column("usage_samples", BigInteger, nullable=False, default=0),
    Column("total_cost_usd", Float, nullable=False, default=0.0),
    Column("latency_le_100", BigInteger, nullable=False, default=0),
    Column("latency_le_250", BigInteger, nullable=False, default=0),
    Column("latency_le_500", BigInteger, nullable=False, default=0),
    Column("latency_le_1000", BigInteger, nullable=False, default=0),
    Column("latency_le_2000", BigInteger, nullable=False, default=0),
    Column("latency_le_5000", BigInteger, nullable=False, default=0),
    Column("latency_le_10000", BigInteger, nullable=False, default=0),
    Column("latency_le_30000", BigInteger, nullable=False, default=0),
    Column("latency_le_60000", BigInteger, nullable=False, default=0),
    Column("latency_gt_60000", BigInteger, nullable=False, default=0),
    Column("last_updated_at", BigInteger, nullable=False),
    Index("idx_traffic_hourly_hour", "hour_start"),
)

GOVERNANCE_REPORT_SNAPSHOTS = Table(
    "governance_report_snapshots",
    METADATA,
    Column("id", String(64), primary_key=True),
    Column("generated_at", BigInteger, nullable=False),
    Column("trigger_type", String(16), nullable=False),
    Column("window_days", Integer, nullable=False, default=0),
    Column("horizon_days", Integer, nullable=False, default=0),
    Column("hourly_days", Integer, nullable=False, default=0),
    Column("hourly_horizon_hours", Integer, nullable=False, default=0),
    Column("dataset_count", BigInteger, nullable=False, default=0),
    Column("total_rows", BigInteger, nullable=False, default=0),
    Column("eligible_rows", BigInteger, nullable=False, default=0),
    Column("archive_status", String(32), nullable=False, default="NOT_ARCHIVED"),
    Column("archive_target", String(16), nullable=True),
    Column("archive_location", String(512), nullable=True),
    Column("archive_error", String(512), nullable=True),
    Column("payload_hash", String(64), nullable=False),
    Column("payload_size_bytes", BigInteger, nullable=False, default=0),
    Column("payload_json", Text, nullable=False),
    Column("created_at", BigInteger, nullable=False),
    Column("updated_at", BigInteger, nullable=False),
    Index("idx_governance_snapshots_generated", "generated_at"),
    Index("idx_governance_snapshots_archive", "archive_status"),
)

GOVERNANCE_ARCHIVE_OBJECTS = Table(
    "governance_archive_objects",
    METADATA,
    Column("id", String(64), primary_key=True),
    Column("snapshot_id", String(64), nullable=False),
    Column("target", String(16), nullable=False),
    Column("location", String(512), nullable=False),
    Column("object_key", String(512), nullable=False),
    Column("bucket", String(128), nullable=True),
    Column("checksum_sha256", String(64), nullable=False),
    Column("size_bytes", BigInteger, nullable=False, default=0),
    Column("verification_status", String(32), nullable=False, default="UNVERIFIED"),
    Column("verification_method", String(32), nullable=True),
    Column("last_verified_at", BigInteger, nullable=True),
    Column("last_verification_error", String(512), nullable=True),
    Column("verification_count", Integer, nullable=False, default=0),
    Column("restore_status", String(32), nullable=False, default="UNVERIFIED"),
    Column("last_restore_verified_at", BigInteger, nullable=True),
    Column("restore_verification_count", Integer, nullable=False, default=0),
    Column("lifecycle_policy", String(128), nullable=False),
    Column("lifecycle_retention_days", Integer, nullable=False, default=0),
    Column("lifecycle_expires_at", BigInteger, nullable=True),
    Column("archived_at", BigInteger, nullable=False),
    Column("created_at", BigInteger, nullable=False),
    Column("updated_at", BigInteger, nullable=False),
    Index("idx_archive_objects_snapshot", "snapshot_id"),
    Index("idx_archive_objects_target", "target"),
    Index("idx_archive_objects_verification", "verification_status"),
    Index("idx_archive_objects_lifecycle", "lifecycle_expires_at"),
)

CALIBRATION_EXPERIMENTS = Table(
    "calibration_experiments",
    METADATA,
    Column("id", String(64), primary_key=True),
    Column("version", Integer, nullable=False, default=0),
    Column("mode", String(32), nullable=False),
    Column("parameter", String(128), nullable=False),
    Column("target_rule", String(64), nullable=True),
    Column("baseline_value", String(64), nullable=True),
    Column("candidate_value", String(64), nullable=False),
    Column("canary_percent", Integer, nullable=False, default=0),
    Column("duration_minutes", Integer, nullable=False),
    Column("min_samples", Integer, nullable=False),
    Column("plan_id", String(64), nullable=True),
    Column("stop_on_active_alert", Boolean, nullable=True),
    Column("stop_when_min_samples_reached", Boolean, nullable=True),
    Column("max_failure_rate_increase", Float, nullable=True),
    Column("max_rate_limit_rate_increase", Float, nullable=True),
    Column("max_absolute_failure_rate", Float, nullable=True),
    Column("max_absolute_rate_limit_rate", Float, nullable=True),
    Column("max_latency_increase_ratio", Float, nullable=True),
    Column("status", String(32), nullable=False),
    Column("outcome", String(64), nullable=True),
    Column("decision_reason", String(512), nullable=True),
    Column("active_slot", String(16), nullable=True, unique=True),
    Column("previous_overridden", Boolean, nullable=False, default=False),
    Column("previous_base_weight", Float, nullable=True),
    Column("previous_canary_weight", Float, nullable=True),
    Column("previous_canary_percent", Integer, nullable=True),
    Column("previous_enabled", Boolean, nullable=True),
    Column("previous_description", String(255), nullable=True),
    Column("applied_base_weight", Float, nullable=True),
    Column("applied_canary_weight", Float, nullable=True),
    Column("applied_canary_percent", Integer, nullable=True),
    Column("created_by", String(64), nullable=True),
    Column("notes", String(512), nullable=False, default=""),
    Column("created_at", BigInteger, nullable=False),
    Column("started_at", BigInteger, nullable=False),
    Column("ends_at", BigInteger, nullable=False),
    Column("ended_at", BigInteger, nullable=True),
    Column("promoted_at", BigInteger, nullable=True),
    Index("idx_calibration_experiments_status", "status"),
    Index("idx_calibration_experiments_started_at", "started_at"),
)

CALIBRATION_EXPERIMENT_METRICS_DAILY = Table(
    "calibration_experiment_metrics_daily",
    METADATA,
    Column("id", String(64), primary_key=True),
    Column("experiment_id", String(64), nullable=False),
    Column("variant", String(32), nullable=False),
    Column("date", String(10), nullable=False),
    Column("attempts", BigInteger, nullable=False, default=0),
    Column("successes", BigInteger, nullable=False, default=0),
    Column("failures", BigInteger, nullable=False, default=0),
    Column("rate_limited", BigInteger, nullable=False, default=0),
    Column("total_latency_millis", BigInteger, nullable=False, default=0),
    Column("last_updated_at", BigInteger, nullable=False),
    UniqueConstraint(
        "experiment_id", "variant", "date", name="ux_calibration_experiment_metric_day"
    ),
    Index("idx_calibration_experiment_metric_exp", "experiment_id"),
    Index("idx_calibration_experiment_metric_date", "date"),
)

CALIBRATION_EXPERIMENT_PLANS = Table(
    "calibration_experiment_plans",
    METADATA,
    Column("id", String(64), primary_key=True),
    Column("version", Integer, nullable=False, default=0),
    Column("mode", String(32), nullable=False),
    Column("parameter", String(128), nullable=False),
    Column("candidate_value", String(64), nullable=False),
    Column("canary_percent", Integer, nullable=False, default=0),
    Column("duration_minutes", Integer, nullable=False),
    Column("min_samples", Integer, nullable=False),
    Column("notes", String(512), nullable=False, default=""),
    Column("stop_on_active_alert", Boolean, nullable=False, default=True),
    Column("stop_when_min_samples_reached", Boolean, nullable=False, default=False),
    Column("max_failure_rate_increase", Float, nullable=True),
    Column("max_rate_limit_rate_increase", Float, nullable=True),
    Column("max_absolute_failure_rate", Float, nullable=True),
    Column("max_absolute_rate_limit_rate", Float, nullable=True),
    Column("max_latency_increase_ratio", Float, nullable=True),
    Column("scheduled_at", BigInteger, nullable=False),
    Column("enabled", Boolean, nullable=False, default=True),
    Column("status", String(32), nullable=False),
    Column("experiment_id", String(64), nullable=True),
    Column("last_error", String(512), nullable=True),
    Column("created_by", String(64), nullable=True),
    Column("created_at", BigInteger, nullable=False),
    Column("started_at", BigInteger, nullable=True),
    Column("ended_at", BigInteger, nullable=True),
    Column("updated_at", BigInteger, nullable=False),
    Index("idx_calibration_plan_due", "status", "enabled", "scheduled_at"),
    Index("idx_calibration_plan_experiment", "experiment_id"),
)

LEGACY_TABLES = {
    "users",
    "api_keys",
    "models",
    "sessions",
    "archived_sessions",
    "api_key_quotas",
    "model_switches",
    "management_audit",
    "relay_policies",
    "relay_scheduling_rules",
    "model_traffic_daily",
    "model_traffic_breakdown_daily",
    "model_traffic_hourly",
    "operational_events",
    "operational_metrics_daily",
    "governance_report_snapshots",
    "governance_archive_objects",
    "calibration_experiments",
    "calibration_experiment_metrics_daily",
    "calibration_experiment_plans",
}


class Database:
    def __init__(self, url: str, sqlite_synchronous: str = "FULL") -> None:
        connect_args: dict[str, Any] = {}
        self.sqlite_synchronous = sqlite_synchronous.upper()
        if url.startswith("sqlite:"):
            connect_args = {"check_same_thread": False, "timeout": 5}
        self.engine: Engine = create_engine(
            url,
            future=True,
            pool_pre_ping=True,
            connect_args=connect_args,
        )
        if url.startswith("sqlite:"):
            event.listen(self.engine, "connect", self._configure_sqlite)

    def _configure_sqlite(self, dbapi_connection: Any, _connection_record: Any) -> None:
        cursor = dbapi_connection.cursor()
        try:
            cursor.execute("PRAGMA journal_mode=WAL")
            cursor.execute("PRAGMA busy_timeout=5000")
            cursor.execute("PRAGMA foreign_keys=ON")
            synchronous = self.sqlite_synchronous
            if synchronous not in ("FULL", "NORMAL"):
                synchronous = "FULL"
            cursor.execute(f"PRAGMA synchronous={synchronous}")
        finally:
            cursor.close()

    def migrate(self) -> None:
        lock_connection: Connection | None = None
        if self.engine.dialect.name == "postgresql":
            lock_connection = self.engine.connect()
            lock_connection.execute(text("SELECT pg_advisory_lock(795812341)"))
            lock_connection.commit()
        try:
            self._migrate_locked()
        finally:
            if lock_connection is not None:
                try:
                    lock_connection.execute(text("SELECT pg_advisory_unlock(795812341)"))
                    lock_connection.commit()
                finally:
                    lock_connection.close()

    def _migrate_locked(self) -> None:
        from .migrations import MIGRATIONS

        existing = set(inspect(self.engine).get_table_names())
        if "schema_migrations" not in existing:
            legacy = existing & LEGACY_TABLES
            if legacy:
                names = ", ".join(sorted(legacy)[:6])
                raise MigrationConflictError(
                    "检测到旧 Java 服务数据库但没有 schema_migrations；"
                    f"请先执行离线迁移/ETL，不要直接启动新版。发现表: {names}"
                )
            with self.engine.begin() as conn:
                SCHEMA_MIGRATIONS.create(conn, checkfirst=True)

        with self.engine.begin() as conn:
            applied = {row[0] for row in conn.execute(select(SCHEMA_MIGRATIONS.c.version)).all()}
            for version, migration in MIGRATIONS:
                if version in applied:
                    continue
                migration(conn)
                conn.execute(
                    SCHEMA_MIGRATIONS.insert().values(
                        version=version,
                        applied_at=utc_now_ms(),
                    )
                )

    def dispose(self) -> None:
        self.engine.dispose()

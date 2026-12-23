from __future__ import annotations

import ipaddress
from pathlib import Path
from typing import Literal

from pydantic import AliasChoices, Field
from pydantic_settings import BaseSettings, SettingsConfigDict


class ConfigurationError(ValueError):
    pass


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
        case_sensitive=False,
        validate_by_name=True,
    )

    version: str = "0.1.0"
    port: int = Field(default=8080, ge=1, le=65535)
    # 文档/部署一直使用 RELAY_RUNTIME_MODE；字段名 runtime_mode 默认只会匹配 RUNTIME_MODE。
    # 用 AliasChoices 同时兼容两种写法，避免生产模式守卫被静默跳过。
    runtime_mode: Literal["development", "production", "test"] = Field(
        default="development",
        validation_alias=AliasChoices("RELAY_RUNTIME_MODE", "RUNTIME_MODE"),
    )

    openrouter_api_key: str = ""
    openrouter_base_url: str = "https://openrouter.ai/api/v1"
    relay_admin_username: str = ""
    database_url: str = ""
    data_dir: Path = Path("data")
    relay_allow_sqlite_production: bool = False
    relay_sqlite_synchronous: Literal["FULL", "NORMAL"] = "FULL"

    relay_rate_limit_ip_rpm: int = 20
    relay_rate_limit_global_rpm: int = 500
    relay_compat_anonymous_loopback: bool = False
    relay_compat_local_token: str = ""
    relay_compat_auto_route_unknown_models: bool = True

    relay_upstream_max_concurrency: int = Field(default=4, ge=1, le=1000)
    relay_upstream_queue_wait_ms: int = Field(default=200, ge=0, le=600_000)
    relay_coordination_lease_ms: int = Field(default=30_000, ge=1_000)
    relay_upstream_slot_lease_ms: int = Field(default=360_000, ge=1_000)
    relay_upstream_connect_timeout_ms: int = 5_000
    relay_upstream_read_timeout_ms: int = 300_000
    relay_stream_timeout_ms: int = 300_000
    relay_upstream_max_retries: int = 2
    relay_429_backoff_ms: int = 30_000

    relay_governance_archive_mode: str = "local"
    relay_governance_archive_local_directory: str = ""
    governance_s3_endpoint: str = ""
    governance_s3_region: str = "us-east-1"
    governance_s3_bucket: str = ""
    governance_s3_prefix: str = "governance/snapshots"
    governance_s3_access_key: str = ""
    governance_s3_secret_key: str = ""
    governance_s3_session_token: str = ""

    relay_session_retention_days: int = Field(default=30, ge=1)
    relay_session_max_messages: int = Field(default=40, ge=1)
    # 会话快照压缩：显式 session_id 会话最多保留 N 条/字节；
    # 无 session_id 的隐式单次会话只保留最近尾部。
    relay_session_max_bytes: int = Field(default=262_144, ge=512)
    relay_session_implicit_max_messages: int = Field(default=4, ge=1, le=200)
    relay_session_implicit_max_bytes: int = Field(default=16_384, ge=512)
    relay_session_archive_after_days: int = Field(default=7, ge=0)
    relay_session_archive_batch_size: int = Field(default=200, ge=1, le=1_000)
    relay_session_cleanup_enabled: bool = True
    relay_session_cleanup_interval_seconds: int = Field(default=3_600, ge=1)
    relay_session_cleanup_initial_delay_seconds: int = Field(default=60, ge=0)
    relay_quota_default_daily_token_limit: int = 1_000_000_000
    relay_quota_default_request_window_limit: int = Field(default=0, ge=0)
    relay_background_tasks_enabled: bool = True
    # 每日模型检查：启动先执行一次，此后每天本地 00:00 刷新免费目录，
    # 每个模型间隔询问 N 次（默认 3 次，间隔 10 秒），成功 >= 多数（2/3）则当日可用。
    relay_daily_model_check_enabled: bool = True
    relay_daily_model_check_attempts: int = Field(default=3, ge=1, le=10)
    relay_daily_model_check_interval_seconds: int = Field(default=10, ge=0, le=3600)
    # 模型池全空/当日判定全部失败后的恢复重试间隔（秒），重试时每模型仅探测 1 次
    relay_daily_model_check_retry_seconds: int = Field(default=1800, ge=60, le=86_400)

    # WP-1 应用内告警评估器（对应旧 relay.alert.*）
    relay_alert_enabled: bool = True
    relay_alert_evaluation_interval_seconds: int = Field(default=60, ge=1)
    relay_alert_window_seconds: int = Field(default=300, ge=1)
    relay_alert_initial_delay_seconds: int = Field(default=30, ge=0)
    relay_alert_minimum_samples: int = Field(default=5, ge=1)
    relay_alert_queue_rejection_rate: float = Field(default=0.05, ge=0.0, le=1.0)
    relay_alert_entry_rate_limit_rate: float = Field(default=0.10, ge=0.0, le=1.0)
    relay_alert_upstream_429_rate: float = Field(default=0.05, ge=0.0, le=1.0)
    relay_alert_switch_rate: float = Field(default=0.50, ge=0.0, le=1.0)
    relay_alert_upstream_error_rate: float = Field(default=0.05, ge=0.0, le=1.0)
    # 运营日指标内存缓冲落库周期
    relay_operational_metrics_flush_interval_seconds: int = Field(default=15, ge=1)

    # WP-3 策略与调度（对应旧 relay.policy.* / relay.scheduling.*）
    relay_policy_cache_seconds: int = Field(default=15, ge=0)
    # 旧 Java 默认 0（仅 priority=0 模型可调度）；Python 默认 99 以保留多模型故障切换，可用策略收紧
    relay_policy_default_scheduling_priority: int = Field(default=99, ge=0, le=99)
    relay_policy_default_scheduling_weight: float = 1.0
    relay_scheduling_rule_cache_seconds: int = Field(default=15, ge=0)

    # WP-4 数据治理 / 快照 / 归档（对应旧 relay.governance.*）
    relay_governance_enabled: bool = True
    relay_governance_audit_retention_days: int = 365
    relay_governance_switch_retention_days: int = 180
    relay_governance_traffic_retention_days: int = 90
    relay_governance_traffic_breakdown_retention_days: int = 90
    relay_governance_traffic_hourly_retention_days: int = 30
    relay_governance_quota_retention_days: int = 180
    relay_governance_operation_event_retention_days: int = 90
    relay_governance_operation_metrics_retention_days: int = 365
    relay_governance_archived_session_retention_days: int = 90
    relay_governance_snapshot_retention_days: int = 180
    relay_governance_batch_size: int = Field(default=500, ge=1)
    relay_governance_max_batches: int = Field(default=1000, ge=1)
    relay_governance_snapshot_window_days: int = Field(default=14, ge=1)
    relay_governance_snapshot_horizon_days: int = Field(default=7, ge=0)
    relay_governance_snapshot_hourly_days: int = Field(default=7, ge=1)
    relay_governance_snapshot_hourly_horizon_hours: int = Field(default=24, ge=0)
    relay_governance_lifecycle_retention_days: int = Field(default=365, ge=0)
    relay_governance_s3_lifecycle_rule_id: str = "openrouter-relay-archive-lifecycle"
    relay_governance_s3_path_style: bool = True
    # WP-4 定时任务（清理 / 快照 / 归档对象校验；对应旧 relay.governance.* 调度器）
    relay_governance_cleanup_interval_seconds: int = Field(default=86_400, ge=1)
    relay_governance_initial_delay_seconds: int = Field(default=120, ge=0)
    relay_governance_snapshot_enabled: bool = True
    relay_governance_snapshot_interval_seconds: int = Field(default=86_400, ge=1)
    relay_governance_snapshot_initial_delay_seconds: int = Field(default=300, ge=0)
    relay_governance_verification_enabled: bool = True
    relay_governance_verification_interval_seconds: int = Field(default=86_400, ge=1)
    relay_governance_verification_initial_delay_seconds: int = Field(default=300, ge=0)
    relay_governance_verification_batch_size: int = Field(default=20, ge=1, le=100)
    relay_governance_restore_verification_enabled: bool = True

    # WP-5 流量画像 / 容量 / 校准（对应旧 relay.traffic.* / relay.capacity.* / relay.calibration.*）
    relay_context_recent_messages: int = Field(default=10, ge=1)
    relay_traffic_window_days: int = Field(default=7, ge=1, le=90)
    relay_traffic_cache_seconds: int = Field(default=30, ge=0)
    relay_traffic_min_samples: int = Field(default=20, ge=1)
    relay_traffic_latency_target_millis: int = Field(default=5_000, ge=1)
    relay_capacity_target_tokens_per_request: int = Field(default=8_000, ge=1)
    relay_capacity_max_recommended_concurrency: int = Field(default=8, ge=1)
    relay_capacity_forecast_default_horizon_days: int = Field(default=7, ge=1)
    relay_capacity_forecast_max_horizon_days: int = Field(default=30, ge=1)
    relay_capacity_hourly_history_default_days: int = Field(default=7, ge=1)
    relay_capacity_hourly_history_max_days: int = Field(default=30, ge=1)
    relay_capacity_hourly_forecast_default_horizon_hours: int = Field(default=24, ge=1)
    relay_capacity_hourly_forecast_max_horizon_hours: int = Field(default=168, ge=1)
    relay_capacity_hourly_forecast_calibration_min_samples: int = Field(default=12, ge=2)
    relay_capacity_hourly_forecast_max_z: float = Field(default=6.0, ge=1.0)
    relay_calibration_experiment_enabled: bool = True
    relay_calibration_experiment_evaluation_interval_seconds: int = Field(default=60, ge=1)
    relay_calibration_experiment_initial_delay_seconds: int = Field(default=30, ge=0)
    relay_calibration_experiment_default_duration_minutes: int = Field(default=60, ge=1)
    relay_calibration_experiment_max_duration_minutes: int = Field(default=1_440, ge=1)
    relay_calibration_experiment_default_canary_percent: int = Field(default=10, ge=1)
    relay_calibration_experiment_max_canary_percent: int = Field(default=25, ge=1)
    relay_calibration_experiment_max_plan_lead_days: int = Field(default=30, ge=0)
    relay_calibration_experiment_default_min_samples: int = Field(default=100, ge=1)
    relay_calibration_experiment_min_samples_floor: int = Field(default=5, ge=1)
    relay_calibration_experiment_default_stop_on_active_alert: bool = True
    relay_calibration_experiment_default_stop_when_min_samples_reached: bool = False
    relay_calibration_experiment_max_failure_rate_increase: float = 0.05
    relay_calibration_experiment_max_rate_limit_rate_increase: float = 0.03
    relay_calibration_experiment_max_absolute_failure_rate: float = 0.20
    relay_calibration_experiment_max_absolute_rate_limit_rate: float = 0.10
    relay_calibration_experiment_max_latency_increase_ratio: float = 1.50

    business_timezone: str = "Asia/Shanghai"
    trust_proxy: bool = False
    trusted_proxy_cidrs: str = ""
    log_level: str = "INFO"

    def sqlalchemy_url(self) -> str:
        if self.database_url.strip():
            url = self.database_url.strip()
            if url.startswith("postgres://"):
                return "postgresql+psycopg://" + url[len("postgres://") :]
            if url.startswith("postgresql://"):
                return "postgresql+psycopg://" + url[len("postgresql://") :]
            return url
        path = (self.data_dir / "relay.db").resolve()
        return "sqlite:///" + path.as_posix()

    def local_archive_directory(self) -> Path:
        if self.relay_governance_archive_local_directory.strip():
            return Path(self.relay_governance_archive_local_directory).resolve()
        return (self.data_dir / "governance-snapshots").resolve()

    def trusted_networks(self) -> list[ipaddress.IPv4Network | ipaddress.IPv6Network]:
        result: list[ipaddress.IPv4Network | ipaddress.IPv6Network] = []
        for raw in self.trusted_proxy_cidrs.split(","):
            value = raw.strip()
            if value:
                result.append(ipaddress.ip_network(value, strict=False))
        return result

    def validate_production(self) -> None:
        if self.runtime_mode != "production":
            return
        self._require_secret("OPENROUTER_API_KEY", self.openrouter_api_key)
        if not self.relay_admin_username.strip() or self._is_placeholder(self.relay_admin_username):
            self._fail("RELAY_ADMIN_USERNAME 未配置为有效值")
        if not self.database_url.strip() and not self.relay_allow_sqlite_production:
            self._fail(
                "生产环境必须配置 DATABASE_URL，或显式设置 RELAY_ALLOW_SQLITE_PRODUCTION=true"
            )
        if self.relay_compat_anonymous_loopback:
            self._fail("生产环境必须设置 RELAY_COMPAT_ANONYMOUS_LOOPBACK=false")
        mode = self.relay_governance_archive_mode.strip().lower()
        if mode in ("", "none"):
            self._fail("RELAY_GOVERNANCE_ARCHIVE_MODE 不能为 none，必须配置 local 或 s3")
        if mode == "local":
            if not str(self.local_archive_directory()):
                self._fail("本地归档目录不能为空")
        elif mode == "s3":
            self._require_configured("GOVERNANCE_S3_ENDPOINT", self.governance_s3_endpoint)
            self._require_configured("GOVERNANCE_S3_BUCKET", self.governance_s3_bucket)
            self._require_secret("GOVERNANCE_S3_ACCESS_KEY", self.governance_s3_access_key)
            self._require_secret("GOVERNANCE_S3_SECRET_KEY", self.governance_s3_secret_key)
        else:
            self._fail(f"不支持的归档模式: {mode}")

    def _require_secret(self, name: str, value: str) -> None:
        if not value.strip() or self._is_placeholder(value):
            self._fail(f"{name} 未配置为有效值")

    def _require_configured(self, name: str, value: str) -> None:
        if not value.strip() or self._is_placeholder(value):
            self._fail(f"{name} 未配置为有效值")

    @staticmethod
    def _is_placeholder(value: str) -> bool:
        normalized = value.strip().lower()
        return (
            normalized.startswith("replace-with")
            or normalized.startswith("your-")
            or normalized.startswith("example")
            or "change-me" in normalized
            or "changeme" in normalized
        )

    def _fail(self, message: str) -> None:
        raise ConfigurationError(f"生产配置校验失败: {message}")

package com.openrouter.relay.governance;

import com.openrouter.relay.config.RelayProperties;

import java.util.function.ToIntFunction;

public enum GovernanceDataset {

    AUDIT("audit", "management_audit", "created_at", false,
            RelayProperties.Governance::getAuditRetentionDays),
    SWITCH("switch", "model_switches", "switch_time", false,
            RelayProperties.Governance::getSwitchRetentionDays),
    TRAFFIC("traffic", "model_traffic_daily", "date", true,
            RelayProperties.Governance::getTrafficRetentionDays),
    TRAFFIC_BREAKDOWN("traffic_breakdown", "model_traffic_breakdown_daily", "date", true,
            RelayProperties.Governance::getTrafficBreakdownRetentionDays),
    TRAFFIC_HOURLY("traffic_hourly", "model_traffic_hourly", "hour_start", false,
            RelayProperties.Governance::getTrafficHourlyRetentionDays),
    QUOTA("quota", "api_key_quotas", "date", true,
            RelayProperties.Governance::getQuotaRetentionDays),
    OPERATIONS_EVENT("operations_event", "operational_events", "occurred_at", false,
            RelayProperties.Governance::getOperationEventRetentionDays),
    OPERATIONS_METRICS("operations_metrics", "operational_metrics_daily", "date", true,
            RelayProperties.Governance::getOperationMetricsRetentionDays),
    ARCHIVED_SESSION("archived_session", "archived_sessions", "archived_at", false,
            RelayProperties.Governance::getArchivedSessionRetentionDays),
    GOVERNANCE_SNAPSHOT("governance_snapshot", "governance_report_snapshots", "generated_at", false,
            RelayProperties.Governance::getSnapshotRetentionDays);

    private final String dataset;
    private final String tableName;
    private final String timeColumn;
    private final boolean dateOnly;
    private final ToIntFunction<RelayProperties.Governance> retentionResolver;

    GovernanceDataset(String dataset, String tableName, String timeColumn, boolean dateOnly,
                      ToIntFunction<RelayProperties.Governance> retentionResolver) {
        this.dataset = dataset;
        this.tableName = tableName;
        this.timeColumn = timeColumn;
        this.dateOnly = dateOnly;
        this.retentionResolver = retentionResolver;
    }

    public String dataset() {
        return dataset;
    }

    public String tableName() {
        return tableName;
    }

    public String timeColumn() {
        return timeColumn;
    }

    public boolean dateOnly() {
        return dateOnly;
    }

    public int retentionDays(RelayProperties.Governance governance) {
        return Math.max(0, retentionResolver.applyAsInt(governance));
    }

    public java.util.List<String> exportColumns() {
        return switch (this) {
            case AUDIT -> java.util.List.of("id", "actor_user_id", "actor_api_key_id", "action",
                    "target_type", "target_id", "detail_json", "created_at");
            case SWITCH -> java.util.List.of("id", "switch_time", "session_id", "from_model", "to_model",
                    "reason", "status", "user_id", "api_key_id", "upstream_status", "error_type",
                    "error_message", "backoff_millis", "retry_count");
            case TRAFFIC -> java.util.List.of("id", "model_id", "date", "attempts", "successes", "failures",
                    "rate_limited", "region_blocked", "timeouts", "total_latency_millis",
                    "max_latency_millis", "last_updated_at");
            case TRAFFIC_BREAKDOWN -> java.util.List.of("id", "model_id", "pool", "request_type", "date",
                    "attempts", "successes", "failures", "rate_limited", "region_blocked", "timeouts",
                    "total_latency_millis", "max_latency_millis", "last_updated_at");
            case TRAFFIC_HOURLY -> java.util.List.of("id", "model_id", "pool", "request_type", "hour_start",
                    "attempts", "successes", "failures", "rate_limited", "region_blocked", "timeouts",
                    "total_latency_millis", "max_latency_millis", "prompt_tokens", "completion_tokens",
                    "total_tokens", "usage_samples", "total_cost_usd", "latency_le_100", "latency_le_250",
                    "latency_le_500", "latency_le_1000", "latency_le_2000", "latency_le_5000",
                    "latency_le_10000", "latency_le_30000", "latency_le_60000", "latency_gt_60000",
                    "last_updated_at");
            case QUOTA -> java.util.List.of("id", "api_key_id", "model_id", "date", "used_tokens",
                    "token_limit", "request_window_used", "request_window_limit");
            case OPERATIONS_EVENT -> java.util.List.of("id", "event_type", "status", "source",
                    "details_json", "occurred_at", "recorded_at");
            case OPERATIONS_METRICS -> java.util.List.of("id", "date", "entry_requests", "rate_limited",
                    "queue_rejected", "chat_requests", "chat_failures", "upstream_attempts",
                    "upstream_failures", "switches", "cooldowns", "backoffs", "last_updated_at");
            case ARCHIVED_SESSION -> java.util.List.of("id", "user_id", "api_key_id", "title",
                    "current_model", "messages_json", "message_count", "created_at", "updated_at",
                    "expires_at", "archived_at");
            case GOVERNANCE_SNAPSHOT -> java.util.List.of("id", "generated_at", "trigger_type",
                    "window_days", "horizon_days", "hourly_days", "hourly_horizon_hours",
                    "dataset_count", "total_rows", "eligible_rows", "archive_status", "archive_target",
                    "archive_location", "archive_error", "payload_hash", "payload_size_bytes", "created_at");
        };
    }}

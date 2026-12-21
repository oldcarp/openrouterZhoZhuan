package com.openrouter.relay.governance;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.coordination.DistributedJobGuard;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.testsupport.SqliteTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DataGovernanceServiceTest {

    @TempDir
    Path tempDir;
    private JdbcTemplate jdbc;
    private RelayProperties properties;
    private DataGovernanceService service;
    private final LocalDateTime now = LocalDateTime.now();
    private final LocalDate today = LocalDate.now();

    @BeforeEach
    void setUp() {
        jdbc = SqliteTestDatabase.jdbc(tempDir, "governance.db");
        createSchema();
        seedRows();
        properties = new RelayProperties();
        properties.getGovernance().setAuditRetentionDays(10);
        properties.getGovernance().setSwitchRetentionDays(10);
        properties.getGovernance().setTrafficRetentionDays(10);
        properties.getGovernance().setTrafficBreakdownRetentionDays(10);
        properties.getGovernance().setTrafficHourlyRetentionDays(10);
        properties.getGovernance().setQuotaRetentionDays(10);
        properties.getGovernance().setOperationEventRetentionDays(10);
        properties.getGovernance().setOperationMetricsRetentionDays(10);
        properties.getGovernance().setArchivedSessionRetentionDays(10);
        properties.getGovernance().setSnapshotRetentionDays(10);
        properties.getGovernance().setBatchSize(1);
        properties.getGovernance().setMaxBatches(1);
        service = new DataGovernanceService(jdbc, properties);
    }

    @Test
    void reportsDatasetCountsCutoffsGroupsAndAggregates() {
        GovernanceReport report = service.report();

        assertThat(report.datasets()).hasSize(10);
        GovernanceReport.DatasetSnapshot audit = snapshot(report, "audit");
        assertThat(audit.totalRows()).isEqualTo(3);
        assertThat(audit.eligibleRows()).isEqualTo(2);
        assertThat(audit.oldestValue()).isNotBlank();
        assertThat(audit.status()).isEqualTo("active");
        assertThat(report.auditByAction()).containsEntry("model.disable", 2L).containsEntry("policy.upsert", 1L);
        assertThat(report.switchesByReason()).containsEntry("rate_limit", 2L).containsEntry("timeout", 1L);
        assertThat(report.switchesByStatus()).containsEntry("success", 3L);
        assertThat(report.trafficByModel()).filteredOn(model -> "model-a".equals(model.modelId()))
                .singleElement().satisfies(model -> {
                    assertThat(model.attempts()).isEqualTo(4);
                    assertThat(model.failures()).isEqualTo(1);
                    assertThat(model.averageLatencyMillis()).isEqualTo(75.0D);
                });
        assertThat(report.quotaRows()).isEqualTo(3);
        assertThat(report.quotaTokens()).isEqualTo(60);
        assertThat(report.quotaRequests()).isEqualTo(6);
        assertThat(report.archivedSessions()).isEqualTo(3);
        assertThat(report.archivedMessages()).isEqualTo(9);
        assertThat(report.archivedByModel()).containsEntry("model-a", 2L).containsEntry("model-b", 1L);
    }

    @Test
    void dryRunAndBatchedCleanupDeleteOnlyExpiredRows() {
        GovernanceCleanupResult dryRun = service.cleanup(true);
        assertThat(dryRun.dryRun()).isTrue();
        assertThat(dryRun.datasets()).allSatisfy(dataset -> {
            assertThat(dataset.eligibleRows()).isEqualTo(2);
            assertThat(dataset.deletedRows()).isZero();
            assertThat(dataset.status()).isEqualTo("dry_run");
        });
        assertThat(snapshot(service.report(), "audit").totalRows()).isEqualTo(3);

        GovernanceCleanupResult firstBatch = service.cleanup(false);
        assertThat(firstBatch.datasets()).allSatisfy(dataset -> {
            assertThat(dataset.deletedRows()).isEqualTo(1);
            assertThat(dataset.batches()).isEqualTo(1);
            assertThat(dataset.truncated()).isTrue();
            assertThat(dataset.status()).isEqualTo("truncated");
        });
        assertThat(snapshot(service.report(), "audit").eligibleRows()).isEqualTo(1);

        GovernanceCleanupResult secondBatch = service.cleanup(false);
        assertThat(secondBatch.datasets()).allSatisfy(dataset -> {
            assertThat(dataset.deletedRows()).isEqualTo(1);
            assertThat(dataset.truncated()).isFalse();
            assertThat(dataset.status()).isEqualTo("completed");
        });
        for (String dataset : new String[]{"audit", "switch", "traffic", "traffic_breakdown", "traffic_hourly", "quota", "operations_event", "operations_metrics", "archived_session", "governance_snapshot"}) {
            GovernanceReport.DatasetSnapshot snapshot = snapshot(service.report(), dataset);
            assertThat(snapshot.totalRows()).isEqualTo(1);
            assertThat(snapshot.eligibleRows()).isZero();
        }
    }

    @Test
    void zeroRetentionDisablesDatasetCleanup() {
        properties.getGovernance().setAuditRetentionDays(0);
        GovernanceReport report = service.report();
        GovernanceReport.DatasetSnapshot audit = snapshot(report, "audit");
        assertThat(audit.status()).isEqualTo("disabled");
        assertThat(audit.eligibleRows()).isZero();

        GovernanceCleanupResult result = service.cleanup(false);
        GovernanceCleanupResult.DatasetCleanup auditCleanup = result.datasets().stream()
                .filter(item -> "audit".equals(item.dataset())).findFirst().orElseThrow();
        assertThat(auditCleanup.status()).isEqualTo("disabled");
        assertThat(auditCleanup.deletedRows()).isZero();
        assertThat(snapshot(service.report(), "audit").totalRows()).isEqualTo(3);
    }

    @Test
    void actualCleanupRespectsDistributedLease() {
        DistributedJobGuard guard = mock(DistributedJobGuard.class);
        when(guard.tryAcquire("data-governance-cleanup")).thenReturn(Optional.empty());
        DataGovernanceService guarded = new DataGovernanceService(jdbc, properties, guard);

        assertThat(guarded.scheduledCleanup()).isNull();
        assertThat(guarded.cleanup(true).dryRun()).isTrue();
        assertThatThrownBy(() -> guarded.cleanup(false))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(409));
    }

    private GovernanceReport.DatasetSnapshot snapshot(GovernanceReport report, String dataset) {
        return report.datasets().stream()
                .filter(item -> dataset.equals(item.dataset()))
                .findFirst().orElseThrow();
    }

    private void createSchema() {
        jdbc.execute("CREATE TABLE management_audit (id INTEGER PRIMARY KEY AUTOINCREMENT, action TEXT, created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE model_switches (id INTEGER PRIMARY KEY AUTOINCREMENT, reason TEXT, status TEXT, switch_time TIMESTAMP)");
        jdbc.execute("CREATE TABLE model_traffic_daily (id TEXT PRIMARY KEY, model_id TEXT, date DATE, attempts INTEGER, successes INTEGER, failures INTEGER, rate_limited INTEGER, region_blocked INTEGER, timeouts INTEGER, total_latency_millis INTEGER, max_latency_millis INTEGER, last_updated_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE model_traffic_breakdown_daily (id TEXT PRIMARY KEY, model_id TEXT, pool TEXT, request_type TEXT, date DATE, attempts INTEGER, successes INTEGER, failures INTEGER, rate_limited INTEGER, region_blocked INTEGER, timeouts INTEGER, total_latency_millis INTEGER, max_latency_millis INTEGER, last_updated_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE model_traffic_hourly (id TEXT PRIMARY KEY, model_id TEXT, pool TEXT, request_type TEXT, hour_start TIMESTAMP, attempts INTEGER, successes INTEGER, failures INTEGER, rate_limited INTEGER, region_blocked INTEGER, timeouts INTEGER, total_latency_millis INTEGER, max_latency_millis INTEGER, prompt_tokens INTEGER, completion_tokens INTEGER, total_tokens INTEGER, usage_samples INTEGER, total_cost_usd REAL, latency_le_100 INTEGER, latency_le_250 INTEGER, latency_le_500 INTEGER, latency_le_1000 INTEGER, latency_le_2000 INTEGER, latency_le_5000 INTEGER, latency_le_10000 INTEGER, latency_le_30000 INTEGER, latency_le_60000 INTEGER, latency_gt_60000 INTEGER, last_updated_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE api_key_quotas (id TEXT PRIMARY KEY, used_tokens INTEGER, request_window_used INTEGER, date DATE)");
        jdbc.execute("CREATE TABLE operational_events (id INTEGER PRIMARY KEY AUTOINCREMENT, event_type TEXT, status TEXT, occurred_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE operational_metrics_daily (id TEXT PRIMARY KEY, date DATE)");
        jdbc.execute("CREATE TABLE archived_sessions (id TEXT PRIMARY KEY, current_model TEXT, message_count INTEGER, archived_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE governance_report_snapshots (id TEXT PRIMARY KEY, generated_at TIMESTAMP)");
    }

    private void seedRows() {
        Timestamp oldTime = Timestamp.valueOf(now.minusDays(20));
        Timestamp recentTime = Timestamp.valueOf(now.minusDays(1));
        jdbc.update("INSERT INTO management_audit(action, created_at) VALUES (?, ?)", "model.disable", oldTime);
        jdbc.update("INSERT INTO management_audit(action, created_at) VALUES (?, ?)", "model.disable", oldTime);
        jdbc.update("INSERT INTO management_audit(action, created_at) VALUES (?, ?)", "policy.upsert", recentTime);
        jdbc.update("INSERT INTO model_switches(reason, status, switch_time) VALUES (?, ?, ?)", "rate_limit", "success", oldTime);
        jdbc.update("INSERT INTO model_switches(reason, status, switch_time) VALUES (?, ?, ?)", "rate_limit", "success", oldTime);
        jdbc.update("INSERT INTO model_switches(reason, status, switch_time) VALUES (?, ?, ?)", "timeout", "success", recentTime);
        jdbc.update("INSERT INTO model_traffic_daily VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                "t1", "model-a", Date.valueOf(today.minusDays(20)), 1, 0, 1, 1, 0, 0, 100, 100, oldTime);
        jdbc.update("INSERT INTO model_traffic_daily VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                "t2", "model-b", Date.valueOf(today.minusDays(20)), 2, 2, 0, 0, 0, 0, 100, 50, oldTime);
        jdbc.update("INSERT INTO model_traffic_daily VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                "t3", "model-a", Date.valueOf(today.minusDays(1)), 3, 3, 0, 0, 0, 0, 200, 80, recentTime);
        jdbc.update("INSERT INTO model_traffic_breakdown_daily VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", "b1", "model-a", "text", "STANDARD", Date.valueOf(today.minusDays(20)), 1, 1, 0, 0, 0, 0, 50, 50, oldTime);
        jdbc.update("INSERT INTO model_traffic_breakdown_daily VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", "b2", "model-b", "text", "TOOL_CALL", Date.valueOf(today.minusDays(20)), 1, 1, 0, 0, 0, 0, 50, 50, oldTime);
        jdbc.update("INSERT INTO model_traffic_breakdown_daily VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", "b3", "model-a", "text", "STANDARD", Date.valueOf(today.minusDays(1)), 1, 1, 0, 0, 0, 0, 50, 50, recentTime);
        String hourlyColumns = "INSERT INTO model_traffic_hourly(id, model_id, pool, request_type, hour_start, attempts, successes, failures, rate_limited, region_blocked, timeouts, total_latency_millis, max_latency_millis, last_updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        jdbc.update(hourlyColumns, "h1", "model-a", "text", "STANDARD", oldTime, 1, 1, 0, 0, 0, 0, 100, 100, oldTime);
        jdbc.update(hourlyColumns, "h2", "model-b", "text", "TOOL_CALL", oldTime, 2, 2, 0, 0, 0, 0, 100, 50, oldTime);
        jdbc.update(hourlyColumns, "h3", "model-a", "text", "STANDARD", recentTime, 3, 3, 0, 0, 0, 0, 200, 80, recentTime);
        jdbc.update("INSERT INTO api_key_quotas VALUES (?, ?, ?, ?)", "q1", 10, 1, Date.valueOf(today.minusDays(20)));
        jdbc.update("INSERT INTO api_key_quotas VALUES (?, ?, ?, ?)", "q2", 20, 2, Date.valueOf(today.minusDays(20)));
        jdbc.update("INSERT INTO api_key_quotas VALUES (?, ?, ?, ?)", "q3", 30, 3, Date.valueOf(today.minusDays(1)));
        jdbc.update("INSERT INTO operational_events(event_type, status, occurred_at) VALUES (?, ?, ?)", "inspection", "failed", oldTime);
        jdbc.update("INSERT INTO operational_events(event_type, status, occurred_at) VALUES (?, ?, ?)", "inspection", "success", oldTime);
        jdbc.update("INSERT INTO operational_events(event_type, status, occurred_at) VALUES (?, ?, ?)", "self-heal", "success", recentTime);
        jdbc.update("INSERT INTO operational_metrics_daily VALUES (?, ?)", "m1", Date.valueOf(today.minusDays(20)));
        jdbc.update("INSERT INTO operational_metrics_daily VALUES (?, ?)", "m2", Date.valueOf(today.minusDays(20)));
        jdbc.update("INSERT INTO operational_metrics_daily VALUES (?, ?)", "m3", Date.valueOf(today.minusDays(1)));
        jdbc.update("INSERT INTO archived_sessions VALUES (?, ?, ?, ?)", "a1", "model-a", 2, oldTime);
        jdbc.update("INSERT INTO archived_sessions VALUES (?, ?, ?, ?)", "a2", "model-a", 3, oldTime);
        jdbc.update("INSERT INTO archived_sessions VALUES (?, ?, ?, ?)", "a3", "model-b", 4, recentTime);
        jdbc.update("INSERT INTO governance_report_snapshots VALUES (?, ?)", "s1", oldTime);
        jdbc.update("INSERT INTO governance_report_snapshots VALUES (?, ?)", "s2", oldTime);
        jdbc.update("INSERT INTO governance_report_snapshots VALUES (?, ?)", "s3", recentTime);
    }
}
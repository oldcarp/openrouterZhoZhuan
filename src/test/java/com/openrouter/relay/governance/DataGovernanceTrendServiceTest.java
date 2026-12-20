package com.openrouter.relay.governance;

import com.openrouter.relay.capacity.CapacityForecastReport;
import com.openrouter.relay.capacity.CapacityForecastService;
import com.openrouter.relay.config.RelayProperties;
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
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DataGovernanceTrendServiceTest {

    @TempDir
    Path tempDir;
    private JdbcTemplate jdbc;
    private final DataGovernanceService governanceService = mock(DataGovernanceService.class);
    private final CapacityForecastService forecastService = mock(CapacityForecastService.class);
    private DataGovernanceTrendService service;

    @BeforeEach
    void setUp() {
        jdbc = SqliteTestDatabase.jdbc(tempDir, "trend.db");
        createSchema();
        LocalDate today = LocalDate.now();
        seed(today.minusDays(4), 2, 0, 2, 40, 1, 5, 1, 0, 0, 1, 0, 0);
        seed(today, 1, 1, 5, 100, 2, 10, 1, 1, 2, 2, 1, 1);
        service = new DataGovernanceTrendService(jdbc, governanceService, forecastService, new RelayProperties());
    }

    @Test
    void comparesCurrentAndPreviousPeriodsAndEmbedsForecastAndRetentionAdvice() {
        GovernanceReport governance = new GovernanceReport(
                LocalDateTime.now(), List.of(
                new GovernanceReport.DatasetSnapshot("audit", "management_audit", 365, 2000, 600,
                        "cutoff", "old", "new", "active"),
                new GovernanceReport.DatasetSnapshot("switch", "model_switches", 180, 900, 100,
                        "cutoff", "old", "new", "active"),
                new GovernanceReport.DatasetSnapshot("traffic", "model_traffic_daily", 0, 100, 0,
                        null, "old", "new", "disabled")),
                Map.of(), Map.of(), Map.of(), List.of(), 0, 0, 0, 0, 0, null, null, Map.of());
        when(governanceService.report()).thenReturn(governance);
        CapacityForecastReport forecast = forecast();
        when(forecastService.report(3, 2)).thenReturn(forecast);

        GovernanceTrendReport report = service.report(3, 2);

        assertThat(report.currentPeriod()).hasSize(3);
        assertThat(report.previousPeriod()).hasSize(3);
        GovernanceTrendReport.DailyPoint today = report.currentPeriod().get(2);
        assertThat(today.auditCount()).isEqualTo(1);
        assertThat(today.switchCount()).isEqualTo(1);
        assertThat(today.trafficAttempts()).isEqualTo(5);
        assertThat(today.trafficFailures()).isEqualTo(1);
        assertThat(today.trafficRateLimited()).isEqualTo(1);
        assertThat(today.trafficTokens()).isEqualTo(100);
        assertThat(today.operationalRequests()).isEqualTo(10);
        assertThat(today.operationalFailures()).isEqualTo(1);
        assertThat(today.eventTotal()).isEqualTo(2);
        assertThat(today.eventFailed()).isEqualTo(1);
        assertThat(today.archivedCount()).isEqualTo(1);
        assertThat(report.comparisons()).filteredOn(item -> "traffic_attempts".equals(item.metric()))
                .singleElement().satisfies(item -> {
                    assertThat(item.currentTotal()).isEqualTo(5);
                    assertThat(item.previousTotal()).isEqualTo(2);
                    assertThat(item.changeRate()).isEqualTo(1.5D);
                    assertThat(item.direction()).isEqualTo("up");
                });
        assertThat(report.retentionRecommendations()).filteredOn(item -> "audit".equals(item.dataset()))
                .singleElement().satisfies(item -> {
                    assertThat(item.action()).isEqualTo("reduce");
                    assertThat(item.recommendedRetentionDays()).isEqualTo(273);
                    assertThat(item.reason()).isEqualTo("high_expired_share");
                });
        assertThat(report.retentionRecommendations()).filteredOn(item -> "switch".equals(item.dataset()))
                .singleElement().satisfies(item -> assertThat(item.action()).isEqualTo("cleanup_now"));
        assertThat(report.retentionRecommendations()).filteredOn(item -> "traffic".equals(item.dataset()))
                .singleElement().satisfies(item -> assertThat(item.reason()).isEqualTo("permanent_retention"));
        assertThat(report.capacityForecast()).isSameAs(forecast);
    }

    private void createSchema() {
        jdbc.execute("CREATE TABLE management_audit (id INTEGER PRIMARY KEY, created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE model_switches (id INTEGER PRIMARY KEY, switch_time TIMESTAMP)");
        jdbc.execute("CREATE TABLE archived_sessions (id INTEGER PRIMARY KEY, archived_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE operational_events (id INTEGER PRIMARY KEY, occurred_at TIMESTAMP, status TEXT)");
        jdbc.execute("CREATE TABLE model_traffic_daily (id TEXT, date DATE, attempts INTEGER, failures INTEGER, rate_limited INTEGER)");
        jdbc.execute("CREATE TABLE api_key_quotas (id TEXT, date DATE, used_tokens INTEGER, request_window_used INTEGER)");
        jdbc.execute("CREATE TABLE operational_metrics_daily (id TEXT, date DATE, entry_requests INTEGER, chat_failures INTEGER, queue_rejected INTEGER, switches INTEGER)");
    }

    private void seed(LocalDate date, int audit, int switches, int attempts, int tokens, int quotaRequests,
                      int opRequests, int opFailures, int queueRejected, int opSwitches,
                      int events, int failedEvents, int archived) {
        Timestamp ts = Timestamp.valueOf(date.atTime(10, 0));
        for (int i = 0; i < audit; i++) {
            jdbc.update("INSERT INTO management_audit(created_at) VALUES (?)", ts);
        }
        for (int i = 0; i < switches; i++) {
            jdbc.update("INSERT INTO model_switches(switch_time) VALUES (?)", ts);
        }
        jdbc.update("INSERT INTO archived_sessions(archived_at) VALUES (?)", ts);
        for (int i = 0; i < events; i++) {
            jdbc.update("INSERT INTO operational_events(occurred_at, status) VALUES (?, ?)",
                    ts, i < failedEvents ? "failed" : "success");
        }
        jdbc.update("INSERT INTO model_traffic_daily VALUES (?, ?, ?, ?, ?)",
                "t-" + date, Date.valueOf(date), attempts, failedEvents, 1);
        jdbc.update("INSERT INTO api_key_quotas VALUES (?, ?, ?, ?)",
                "q-" + date, Date.valueOf(date), tokens, quotaRequests);
        jdbc.update("INSERT INTO operational_metrics_daily VALUES (?, ?, ?, ?, ?, ?)",
                "m-" + date, Date.valueOf(date), opRequests, opFailures, queueRejected, opSwitches);
        if (archived == 0) {
            jdbc.update("DELETE FROM archived_sessions WHERE archived_at = ?", ts);
        }
    }

    private CapacityForecastReport forecast() {
        return new CapacityForecastReport(LocalDateTime.now(), 3, 2, "low",
                7, 140, 2.33D, 46.67D, 1.0D, 20.0D, 8, 160, 0.14D,
                4, 4, 4, "sufficient", List.of(), List.of(), List.of("note"));
    }
}
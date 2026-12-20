package com.openrouter.relay.calibration;

import com.openrouter.relay.capacity.CapacityAdvisorService;
import com.openrouter.relay.capacity.CapacityReport;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.governance.DataGovernanceService;
import com.openrouter.relay.governance.GovernanceReport;
import com.openrouter.relay.metrics.AlertEvaluator;
import com.openrouter.relay.operations.OperationalEventService;
import com.openrouter.relay.operations.OperationalEventSummary;
import com.openrouter.relay.operations.OperationalMetricsService;
import com.openrouter.relay.operations.OperationalMetricsSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ThresholdCalibrationServiceTest {

    private final OperationalMetricsService metricsService = mock(OperationalMetricsService.class);
    private final OperationalEventService eventService = mock(OperationalEventService.class);
    private final CapacityAdvisorService capacityService = mock(CapacityAdvisorService.class);
    private final DataGovernanceService governanceService = mock(DataGovernanceService.class);
    private final AlertEvaluator alertEvaluator = mock(AlertEvaluator.class);
    private final RelayProperties properties = new RelayProperties();
    private ThresholdCalibrationService service;

    @BeforeEach
    void setUp() {
        service = new ThresholdCalibrationService(metricsService, eventService,
                capacityService, governanceService, alertEvaluator, properties);
    }

    @Test
    void recommendsTightenedThresholdsFromHealthyHighVolumeTraffic() {
        properties.getGovernance().setTrafficRetentionDays(60);
        when(metricsService.summary(90)).thenReturn(new OperationalMetricsSummary(
                90, 100_000, 1_000, 5, 1_000, 10, 1_000, 10, 100, 5, 10));
        when(eventService.summary(90)).thenReturn(new OperationalEventSummary(
                90, 1, 0, 0, 1, Map.of("backup-drill", 1L), Map.of("failed", 1L),
                List.of(new OperationalEventSummary.TypeSummary("backup-drill", 1, 0, 0, 1)),
                LocalDateTime.now().minusHours(1), LocalDateTime.now().minusHours(1)));
        when(capacityService.report(90)).thenReturn(capacityReport(4, 5, 10, 12, 1.0D, 1.5D, 1_000, 100));
        when(governanceService.report()).thenReturn(new GovernanceReport(
                LocalDateTime.now(), List.of(new GovernanceReport.DatasetSnapshot(
                        "traffic", "model_traffic_daily", 60, 1_000, 50, "2026-01-01",
                        "2025-01-01", "2026-02-01", "active")),
                Map.of(), Map.of(), Map.of(), List.of(), 0, 0, 0, 0, 0, null, null, Map.of()));
        when(alertEvaluator.statuses()).thenReturn(List.of(
                new AlertEvaluator.AlertStatus("upstream_error_rate", true, 0.1D, 0.05D, 1, 10, 10, 1L)));

        CalibrationReport report = service.report(90);

        assertThat(report.activeAlerts()).isEqualTo(1);
        assertThat(report.governanceDatasetCount()).isEqualTo(1);
        assertThat(report.governanceEligibleRows()).isEqualTo(50);
        assertThat(report.warnings()).anyMatch(item -> item.startsWith("operational_events_failed"))
                .anyMatch(item -> item.startsWith("active_alerts"))
                .anyMatch(item -> item.startsWith("governance_eligible_rows"));
        assertRecommendation(report, "relay.upstream-concurrency.max-requests", "5", true);
        assertRecommendation(report, "relay.context.recent-messages", "12", true);
        assertRecommendation(report, "scheduling.traffic_performance.weight", "1.5000", true);
        assertRecommendation(report, "relay.alert.upstream-429-rate", "0.0250", true);
        assertRecommendation(report, "relay.alert.upstream-error-rate", "0.0250", true);
        assertRecommendation(report, "relay.alert.entry-rate-limit-rate", "0.0500", true);
        assertRecommendation(report, "relay.alert.switch-rate", "0.2500", true);
        assertRecommendation(report, "relay.alert.minimum-samples", "20", true);
        assertRecommendation(report, "relay.governance.traffic-retention-days", "90", true);
    }

    @Test
    void neverLoosensThresholdWhenObservedRateIsAboveCurrent() {
        when(metricsService.summary(7)).thenReturn(new OperationalMetricsSummary(
                7, 100, 0, 0, 100, 0, 100, 0, 0, 20, 0));
        when(eventService.summary(7)).thenReturn(new OperationalEventSummary(
                7, 0, 0, 0, 0, Map.of(), Map.of(), List.of(), null, null));
        when(capacityService.report(7)).thenReturn(capacityReport(4, 4, 10, 10, 1.0D, 1.0D, 100, 100));
        when(governanceService.report()).thenReturn(new GovernanceReport(
                LocalDateTime.now(), List.of(), Map.of(), Map.of(), Map.of(), List.of(),
                0, 0, 0, 0, 0, null, null, Map.of()));
        when(alertEvaluator.statuses()).thenReturn(List.of());

        CalibrationReport report = service.report(7);
        CalibrationRecommendation recommendation = recommendation(report, "relay.alert.upstream-429-rate");

        assertThat(recommendation.currentValue()).isEqualTo("0.0500");
        assertThat(recommendation.recommendedValue()).isEqualTo("0.0500");
        assertThat(recommendation.changeRecommended()).isFalse();
        assertThat(recommendation.reason()).isEqualTo("observed_above_threshold_keep_strict");
        assertThat(report.warnings()).isEmpty();
    }

    @Test
    void rejectsInvalidWindow() {
        assertThatThrownBy(() -> service.report(91))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(400));
    }

    private CapacityReport capacityReport(int currentConc, int recConc, int currentRecent, int recRecent,
                                          double currentWeight, double recWeight, long attempts, long quotaRequests) {
        return new CapacityReport(
                LocalDateTime.now(), 90, attempts, attempts, 10, 5, 0, 5,
                0.99D, 0.01D, 0.005D, 1_000.0D, 1_000_000, quotaRequests, 10_000.0D,
                currentConc, recConc, recConc != currentConc ? "capacity_headroom" : "stable",
                4.0D, 240.0D, 300.0D, currentRecent, recRecent,
                recRecent != currentRecent ? "increase_context_capacity" : "stable",
                currentWeight, recWeight, recWeight != currentWeight ? "increase_traffic_weight" : "stable",
                List.of());
    }

    private void assertRecommendation(CalibrationReport report, String parameter,
                                      String expectedValue, boolean changed) {
        CalibrationRecommendation recommendation = recommendation(report, parameter);
        assertThat(recommendation.recommendedValue()).isEqualTo(expectedValue);
        assertThat(recommendation.changeRecommended()).isEqualTo(changed);
    }

    private CalibrationRecommendation recommendation(CalibrationReport report, String parameter) {
        return report.recommendations().stream()
                .filter(item -> parameter.equals(item.parameter()))
                .findFirst().orElseThrow();
    }
}
package com.openrouter.relay.capacity;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.traffic.HourlyLatencyHistogram;
import com.openrouter.relay.traffic.HourlyTrafficPoint;
import com.openrouter.relay.traffic.ModelTrafficStatsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CapacityHourlyServiceTest {

    private final ModelTrafficStatsService trafficService = mock(ModelTrafficStatsService.class);
    private final RelayProperties properties = new RelayProperties();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-20T12:30:00Z"), ZoneOffset.UTC);
    private CapacityHourlyService service;

    @BeforeEach
    void setUp() {
        properties.getTraffic().setMinSamples(2);
        service = new CapacityHourlyService(trafficService, properties, clock);
    }

    @Test
    void buildsHourlySeriesPeakTimeOfDayProfileAndForecastInterval() {
        when(trafficService.hourlyTraffic(2)).thenReturn(List.of(
                point("2026-12-19T10:00", 10, 10, 0, 0, 1_000),
                point("2026-12-19T11:00", 5, 5, 0, 0, 500),
                point("2026-12-20T10:00", 20, 18, 2, 1, 2_000),
                point("2026-12-20T12:00", 3, 3, 0, 0, 300)));

        CapacityHourlyReport report = service.report(2, 24);

        assertThat(report.confidence()).isEqualTo("low");
        assertThat(report.totalAttempts()).isEqualTo(38);
        assertThat(report.totalSuccesses()).isEqualTo(36);
        assertThat(report.totalFailures()).isEqualTo(2);
        assertThat(report.totalRateLimited()).isEqualTo(1);
        assertThat(report.averageLatencyMillis()).isEqualTo(100.0D);
        assertThat(report.observedHours()).isEqualTo(4);
        assertThat(report.peakHourStart()).isEqualTo(LocalDateTime.parse("2026-12-20T10:00"));
        assertThat(report.peakHourlyAttempts()).isEqualTo(20);
        assertThat(report.peakHourOfDay()).isEqualTo(10);
        assertThat(report.hourlySeries()).hasSize(37);
        assertThat(report.hourlySeries().stream()
                .filter(item -> item.hourStart().equals(LocalDateTime.parse("2026-12-20T11:00")))
                .findFirst().orElseThrow().attempts()).isZero();
        assertThat(report.timeOfDayProfile()).hasSize(24);

        CapacityHourlyReport.TimeOfDayProfile ten =
                report.timeOfDayProfile().get(10);
        assertThat(ten.sampleCount()).isEqualTo(2);
        assertThat(ten.totalAttempts()).isEqualTo(30);
        assertThat(ten.averageAttempts()).isEqualTo(15.0D);
        assertThat(ten.standardDeviation()).isEqualTo(7.0711D);
        assertThat(ten.successRate()).isEqualTo(0.9333D);
        assertThat(ten.rateLimitRate()).isEqualTo(0.0333D);
        assertThat(report.timeOfDayProfile().get(12).sampleCount()).isEqualTo(1);

        CapacityHourlyReport.HourlyForecast tenTomorrow = report.hourlyForecast().stream()
                .filter(item -> item.hourOffset() == 22)
                .findFirst().orElseThrow();
        assertThat(tenTomorrow.hourStart()).isEqualTo(LocalDateTime.parse("2026-12-21T10:00"));
        assertThat(tenTomorrow.sampleCount()).isEqualTo(2);
        assertThat(tenTomorrow.projectedAttempts()).isEqualTo(15);
        assertThat(tenTomorrow.lowerAttempts()).isZero();
        assertThat(tenTomorrow.upperAttempts()).isEqualTo(32);
        assertThat(tenTomorrow.confidence()).isEqualTo("medium");
        assertThat(report.notes()).contains(
                "based_on_hourly_aggregates_with_time_of_day_profile",
                "confidence_interval_is_approximate_normal_95_percent_prediction",
                "variance_floored_at_poisson_mean_for_sparse_counts",
                "current_partial_hour_excluded_from_time_of_day_profile");
    }

    @Test
    void buildsTokenCostLatencyPercentilesAndCalibratedForecastIntervals() {
        properties.getCapacity().setHourlyForecastCalibrationMinSamples(4);
        properties.getCapacity().setHourlyForecastMaxZ(6.0D);
        service = new CapacityHourlyService(trafficService, properties, clock);
        when(trafficService.hourlyTraffic(3)).thenReturn(List.of(
                richPoint("2026-12-18T10:00", 10, 1_000, 0.01D, 5, 3, 2),
                richPoint("2026-12-19T10:00", 10, 1_000, 0.01D, 5, 3, 2),
                richPoint("2026-12-20T10:00", 40, 5_000, 0.05D, 20, 10, 10),
                richPoint("2026-12-18T11:00", 5, 500, 0.005D, 3, 1, 1),
                richPoint("2026-12-19T11:00", 5, 500, 0.005D, 3, 1, 1),
                richPoint("2026-12-20T11:00", 20, 1_500, 0.015D, 10, 5, 5)));

        CapacityHourlyReport report = service.report(3, 24);

        assertThat(report.totalAttempts()).isEqualTo(90L);
        assertThat(report.totalPromptTokens()).isEqualTo(6_175L);
        assertThat(report.totalCompletionTokens()).isEqualTo(3_325L);
        assertThat(report.totalTokens()).isEqualTo(9_500L);
        assertThat(report.usageSamples()).isEqualTo(6L);
        assertThat(report.totalCostUsd()).isBetween(0.094D, 0.096D);
        assertThat(report.averageCostPerRequestUsd()).isBetween(0.001D, 0.0011D);
        assertThat(report.tokenCoverageRate()).isEqualTo(0.0667D);
        assertThat(report.latencyP50Millis()).isGreaterThan(0.0D);
        assertThat(report.latencyP95Millis()).isGreaterThanOrEqualTo(report.latencyP50Millis());
        assertThat(report.intervalCalibrations()).hasSize(3);
        assertThat(report.intervalCalibrations())
                .filteredOn(item -> "attempts".equals(item.metric()))
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.calibrated()).isTrue();
                    assertThat(item.widened()).isTrue();
                    assertThat(item.intervalMultiplier()).isGreaterThan(1.0D);
                    assertThat(item.method()).isEqualTo("empirical_loo_residual_q95");
                });

        CapacityHourlyReport.TimeOfDayProfile ten = report.timeOfDayProfile().get(10);
        assertThat(ten.averageTokens()).isEqualTo(2_333.3333D);
        assertThat(ten.totalCostUsd()).isBetween(0.069D, 0.071D);
        assertThat(ten.tokenCoverageRate()).isEqualTo(0.05D);
        assertThat(ten.latencyP50Millis()).isGreaterThan(0.0D);

        CapacityHourlyReport.HourlyForecast tenForecast = report.hourlyForecast().stream()
                .filter(item -> item.hourOfDay() == 10)
                .findFirst().orElseThrow();
        assertThat(tenForecast.projectedAttempts()).isEqualTo(20L);
        assertThat(tenForecast.projectedTokens()).isEqualTo(2_334L);
        assertThat(tenForecast.projectedCostUsd()).isBetween(0.023D, 0.024D);
        assertThat(tenForecast.lowerAttempts()).isLessThanOrEqualTo(tenForecast.projectedAttempts());
        assertThat(tenForecast.upperAttempts()).isGreaterThanOrEqualTo(tenForecast.projectedAttempts());
        assertThat(tenForecast.intervalMultiplier()).isGreaterThan(1.0D);
        assertThat(tenForecast.intervalMethod()).isEqualTo("empirical_loo_residual_q95");
        assertThat(report.notes()).contains("token_and_cost_forecast_from_hourly_usage",
                "forecast_interval_empirical_calibration_applied",
                "latency_percentiles_approximated_from_fixed_histogram_buckets");
    }

    @Test
    void usesDefaultIntervalWhenResidualHistoryIsInsufficient() {
        when(trafficService.hourlyTraffic(1)).thenReturn(List.of(
                richPoint("2026-12-20T10:00", 10, 1_000, 0.01D, 10, 0, 0)));

        CapacityHourlyReport report = service.report(1, 2);

        assertThat(report.intervalCalibrations())
                .allSatisfy(item -> {
                    assertThat(item.calibrated()).isFalse();
                    assertThat(item.intervalMultiplier()).isEqualTo(1.0D);
                    assertThat(item.calibratedZ()).isEqualTo(1.96D);
                });
        assertThat(report.notes()).contains("insufficient_residual_samples_for_interval_calibration");
    }

    @Test
    void returnsZeroForecastAndLowConfidenceWhenHourlyDataUnavailable() {
        when(trafficService.hourlyTraffic(1)).thenReturn(List.of());

        CapacityHourlyReport report = service.report(1, 3);

        assertThat(report.confidence()).isEqualTo("low");
        assertThat(report.totalAttempts()).isZero();
        assertThat(report.peakHourStart()).isNull();
        assertThat(report.peakHourOfDay()).isNull();
        assertThat(report.hourlySeries()).hasSize(13);
        assertThat(report.timeOfDayProfile()).hasSize(24);
        assertThat(report.hourlyForecast()).hasSize(3)
                .allSatisfy(item -> {
                    assertThat(item.projectedAttempts()).isZero();
                    assertThat(item.lowerAttempts()).isZero();
                    assertThat(item.upperAttempts()).isZero();
                    assertThat(item.confidence()).isEqualTo("low");
                });
        assertThat(report.notes()).contains("hourly_data_unavailable", "short_hourly_history_low_confidence");
    }

    @Test
    void validatesHourlyWindowBounds() {
        assertThatThrownBy(() -> service.report(0, 24)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.report(31, 24)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.report(7, 0)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.report(7, 169)).isInstanceOf(ApiException.class);
    }

    private HourlyTrafficPoint richPoint(String hour, long attempts, long tokens, double costUsd,
                                         long le100, long le500, long le2000) {
        long successes = attempts;
        long promptTokens = Math.round(tokens * 0.65D);
        long completionTokens = tokens - promptTokens;
        HourlyLatencyHistogram histogram = new HourlyLatencyHistogram(
                le100, 0L, le500, 0L, le2000, 0L, 0L, 0L, 0L, 0L);
        return new HourlyTrafficPoint(LocalDateTime.parse(hour), attempts, successes, 0L, 0L,
                0L, 0L, Math.max(100L, attempts * 150L), 2_000L, promptTokens, completionTokens,
                tokens, 1L, costUsd, histogram);
    }

    private HourlyTrafficPoint point(String hour, long attempts, long successes, long failures,
                                     long rateLimited, long latencyMillis) {
        return new HourlyTrafficPoint(LocalDateTime.parse(hour), attempts, successes, failures,
                rateLimited, 0, 0, latencyMillis);
    }
}
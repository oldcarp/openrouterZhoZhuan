package com.openrouter.relay.capacity;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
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

    private HourlyTrafficPoint point(String hour, long attempts, long successes, long failures,
                                     long rateLimited, long latencyMillis) {
        return new HourlyTrafficPoint(LocalDateTime.parse(hour), attempts, successes, failures,
                rateLimited, 0, 0, latencyMillis);
    }
}
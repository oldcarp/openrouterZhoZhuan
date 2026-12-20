package com.openrouter.relay.capacity;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.quota.ledger.QuotaUsageEntity;
import com.openrouter.relay.quota.ledger.QuotaUsageRepository;
import com.openrouter.relay.traffic.DailyTrafficPoint;
import com.openrouter.relay.traffic.ModelTrafficStatsService;
import com.openrouter.relay.traffic.TrafficBreakdownSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CapacityForecastServiceTest {

    private final ModelTrafficStatsService trafficService = mock(ModelTrafficStatsService.class);
    private final CapacityAdvisorService capacityService = mock(CapacityAdvisorService.class);
    private final QuotaUsageRepository quotaRepository = mock(QuotaUsageRepository.class);
    private final RelayProperties properties = new RelayProperties();
    private CapacityForecastService service;

    @BeforeEach
    void setUp() {
        service = new CapacityForecastService(trafficService, capacityService, quotaRepository, properties);
    }

    @Test
    void forecastsVolumeTokensConcurrencyAndBreakdown() {
        LocalDate today = LocalDate.now();
        List<DailyTrafficPoint> points = new ArrayList<>();
        List<QuotaUsageEntity> quotas = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            LocalDate date = today.minusDays(6L - i);
            points.add(new DailyTrafficPoint(date, (i + 1) * 10L, (i + 1) * 10L, 0, 0, 0, 0, 100));
            quotas.add(quota(date, (i + 1) * 100));
        }
        when(trafficService.dailyTraffic(7)).thenReturn(points);
        when(trafficService.breakdownSummaries(7)).thenReturn(List.of(
                new TrafficBreakdownSummary("text", "STANDARD", 280, 275, 5, 2, 0, 1,
                        28_000, 1_000, 0.9821D, 0.0071D, 100.0D)));
        when(quotaRepository.findByDateGreaterThanEqual(any())).thenReturn(quotas);
        when(capacityService.report(7)).thenReturn(capacityReport());

        CapacityForecastReport report = service.report(7, null);

        assertThat(report.horizonDays()).isEqualTo(7);
        assertThat(report.confidence()).isEqualTo("high");
        assertThat(report.historyAttempts()).isEqualTo(280);
        assertThat(report.historyTokens()).isEqualTo(2_800);
        assertThat(report.dailyAttemptSlope()).isEqualTo(10.0D);
        assertThat(report.dailyTokenSlope()).isEqualTo(100.0D);
        assertThat(report.projectedAttempts()).isEqualTo(525);
        assertThat(report.projectedTokens()).isEqualTo(5_250);
        assertThat(report.projectedGrowthRate()).isEqualTo(0.875D);
        assertThat(report.currentConcurrency()).isEqualTo(4);
        assertThat(report.recommendedConcurrency()).isEqualTo(5);
        assertThat(report.projectedConcurrency()).isEqualTo(10);
        assertThat(report.concurrencyRisk()).isEqualTo("exceeds_configured_advice_limit");
        assertThat(report.dailyForecast()).hasSize(7);
        assertThat(report.dailyForecast().get(0).projectedAttempts()).isEqualTo(60);
        assertThat(report.dailyForecast().get(6).projectedAttempts()).isEqualTo(90);
        assertThat(report.breakdowns()).singleElement().satisfies(item -> {
            assertThat(item.pool()).isEqualTo("text");
            assertThat(item.requestType()).isEqualTo("STANDARD");
            assertThat(item.share()).isEqualTo(1.0D);
        });
        assertThat(report.notes()).contains("based_on_daily_aggregates_no_intraday_peak_prediction");
    }

    @Test
    void validatesHistoryAndHorizonBounds() {
        assertThatThrownBy(() -> service.report(0, 7)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.report(7, 31)).isInstanceOf(ApiException.class);
    }

    private QuotaUsageEntity quota(LocalDate date, int tokens) {
        QuotaUsageEntity entity = new QuotaUsageEntity();
        entity.setDate(date);
        entity.setUsedTokens(tokens);
        entity.setRequestWindowUsed(1);
        return entity;
    }

    private CapacityReport capacityReport() {
        return new CapacityReport(
                LocalDateTime.now(), 7, 280, 275, 5, 2, 0, 1,
                0.9821D, 0.0179D, 0.0071D, 100.0D, 2_800, 7, 400.0D,
                4, 5, "capacity_headroom", 40.0D, 2_400.0D, 3_000.0D,
                10, 10, "stable", 1.0D, 1.0D, "stable", List.of());
    }
}
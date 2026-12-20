package com.openrouter.relay.capacity;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.quota.ledger.QuotaUsageEntity;
import com.openrouter.relay.quota.ledger.QuotaUsageRepository;
import com.openrouter.relay.scheduler.rule.SchedulingRuleConfiguration;
import com.openrouter.relay.scheduler.rule.SchedulingRuleService;
import com.openrouter.relay.traffic.ModelTrafficProfile;
import com.openrouter.relay.traffic.ModelTrafficStatsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CapacityAdvisorServiceTest {

    private final ModelTrafficStatsService trafficStatsService = mock(ModelTrafficStatsService.class);
    private final QuotaUsageRepository quotaUsageRepository = mock(QuotaUsageRepository.class);
    private final SchedulingRuleService schedulingRuleService = mock(SchedulingRuleService.class);
    private final RelayProperties properties = new RelayProperties();
    private CapacityAdvisorService service;

    @BeforeEach
    void setUp() {
        when(schedulingRuleService.get("traffic_performance")).thenReturn(configuration(1.0D));
        service = new CapacityAdvisorService(
                trafficStatsService, quotaUsageRepository, schedulingRuleService, properties);
    }

    @Test
    void recommendsConcurrencyAndContextHeadroomFromHealthyTraffic() {
        ModelTrafficProfile profile = new ModelTrafficProfile(
                100, 99, 1, 0, 0, 0, 100_000, 2_000);
        when(trafficStatsService.profiles(7)).thenReturn(Map.of("model-a", profile));
        when(trafficStatsService.score(profile)).thenReturn(0.1D);
        when(quotaUsageRepository.findByDateGreaterThanEqual(any()))
                .thenReturn(List.of(quota("model-a", 60_000, 20)));

        CapacityReport report = service.report(7);

        assertThat(report.totalAttempts()).isEqualTo(100);
        assertThat(report.successRate()).isEqualTo(0.99D);
        assertThat(report.averageLatencyMillis()).isEqualTo(1_000.0D);
        assertThat(report.currentConcurrency()).isEqualTo(4);
        assertThat(report.recommendedConcurrency()).isEqualTo(5);
        assertThat(report.concurrencyRecommendationReason()).isEqualTo("capacity_headroom");
        assertThat(report.currentTheoreticalRpm()).isEqualTo(240.0D);
        assertThat(report.recommendedTheoreticalRpm()).isEqualTo(300.0D);
        assertThat(report.currentRecentMessages()).isEqualTo(10);
        assertThat(report.recommendedRecentMessages()).isEqualTo(12);
        assertThat(report.contextRecommendationReason()).isEqualTo("increase_context_capacity");
        assertThat(report.recommendedTrafficRuleWeight()).isEqualTo(1.0D);
        assertThat(report.models()).singleElement().satisfies(model -> {
            assertThat(model.modelId()).isEqualTo("model-a");
            assertThat(model.trafficScore()).isEqualTo(0.1D);
            assertThat(model.usedTokens()).isEqualTo(60_000);
            assertThat(model.averageTokensPerRequest()).isEqualTo(3_000.0D);
        });
    }

    @Test
    void recommendsThrottlingContextReductionAndHigherTrafficWeightUnderPressure() {
        ModelTrafficProfile profile = new ModelTrafficProfile(
                100, 70, 30, 10, 0, 5, 700_000, 9_000);
        when(trafficStatsService.profiles(7)).thenReturn(Map.of("model-b", profile));
        when(trafficStatsService.score(profile)).thenReturn(0.9D);
        when(quotaUsageRepository.findByDateGreaterThanEqual(any()))
                .thenReturn(List.of(quota("model-b", 300_000, 20)));

        CapacityReport report = service.report(7);

        assertThat(report.recommendedConcurrency()).isEqualTo(3);
        assertThat(report.concurrencyRecommendationReason()).isEqualTo("upstream_pressure");
        assertThat(report.recommendedRecentMessages()).isEqualTo(8);
        assertThat(report.contextRecommendationReason()).isEqualTo("reduce_context_cost");
        assertThat(report.currentTrafficRuleWeight()).isEqualTo(1.0D);
        assertThat(report.recommendedTrafficRuleWeight()).isEqualTo(1.5D);
        assertThat(report.trafficRuleRecommendationReason()).isEqualTo("increase_traffic_weight");
        assertThat(report.averageTokensPerRequest()).isEqualTo(15_000.0D);
    }

    @Test
    void reportsInsufficientSamplesWithoutChangingTuning() {
        when(trafficStatsService.profiles(7)).thenReturn(Map.of());
        when(quotaUsageRepository.findByDateGreaterThanEqual(any())).thenReturn(List.of());

        CapacityReport report = service.report(7);

        assertThat(report.recommendedConcurrency()).isEqualTo(4);
        assertThat(report.concurrencyRecommendationReason()).isEqualTo("insufficient_traffic_samples");
        assertThat(report.recommendedRecentMessages()).isEqualTo(10);
        assertThat(report.contextRecommendationReason()).isEqualTo("insufficient_token_samples");
        assertThat(report.recommendedTrafficRuleWeight()).isEqualTo(1.0D);
        assertThat(report.trafficRuleRecommendationReason()).isEqualTo("insufficient_traffic_samples");
    }

    @Test
    void rejectsInvalidWindow() {
        assertThatThrownBy(() -> service.report(0))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(400));
    }

    private QuotaUsageEntity quota(String modelId, int tokens, int requests) {
        QuotaUsageEntity entity = new QuotaUsageEntity();
        entity.setId(modelId + "-quota");
        entity.setApiKeyId("key-1");
        entity.setModelId(modelId);
        entity.setDate(LocalDate.now());
        entity.setUsedTokens(tokens);
        entity.setTokenLimit(1_000_000);
        entity.setRequestWindowUsed(requests);
        entity.setRequestWindowLimit(0);
        return entity;
    }

    private SchedulingRuleConfiguration configuration(double baseWeight) {
        return new SchedulingRuleConfiguration("traffic_performance", 1.0D, baseWeight,
                null, 0, true, false, null, null, null);
    }
}
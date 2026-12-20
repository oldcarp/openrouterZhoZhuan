package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.ledger.PerApiKeyQuotaLedger;
import com.openrouter.relay.traffic.ModelTrafficProfileProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TrafficAwareSchedulingTest {

    @Test
    void observedTrafficPerformanceChangesModelSelectionAndExplanation() {
        ModelTrafficProfileProvider provider = mock(ModelTrafficProfileProvider.class);
        when(provider.trafficScore(eq("noisy"), any())).thenReturn(0.9D);
        when(provider.trafficScore(eq("healthy"), any())).thenReturn(0.1D);
        QuotaHealthSchedulerStrategy strategy = new QuotaHealthSchedulerStrategy(
                DefaultSchedulingRules.create(provider));
        ModelInfo noisy = model("noisy");
        ModelInfo healthy = model("healthy");
        SchedulingContext context = new SchedulingContext(
                "text", "key-1", 100, 0, 1.0D, 1_000, RequestType.STANDARD);

        ModelInfo chosen = strategy.choose(List.of(noisy, healthy),
                new PerApiKeyQuotaLedger(), "key-1", context);
        SchedulingExplanation explanation = strategy.explain(List.of(noisy, healthy),
                new PerApiKeyQuotaLedger(), "key-1", context);

        assertThat(chosen.getId()).isEqualTo("healthy");
        assertThat(explanation.selectedModel()).isEqualTo("healthy");
        SchedulingExplanation.CandidateEvaluation healthyEvaluation = explanation.candidates().stream()
                .filter(candidate -> "healthy".equals(candidate.modelId()))
                .findFirst().orElseThrow();
        SchedulingExplanation.RuleEvaluation traffic = healthyEvaluation.rules().stream()
                .filter(rule -> "traffic_performance".equals(rule.name()))
                .findFirst().orElseThrow();
        assertThat(traffic.rawScore()).isEqualTo(0.1D);
        assertThat(traffic.contribution()).isEqualTo(0.1D);
    }

    private ModelInfo model(String id) {
        return ModelInfo.builder()
                .id(id)
                .healthScore(100.0D)
                .priority("0")
                .contextLength(2_000L)
                .inputCost(0.0D)
                .outputCost(0.0D)
                .tools(true)
                .build();
    }
}
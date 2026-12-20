package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.ledger.PerApiKeyQuotaLedger;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QuotaHealthSchedulerStrategyRuleConfigTest {

    private final PerApiKeyQuotaLedger quotaLedger = new PerApiKeyQuotaLedger();
    private final SchedulingContext context = new SchedulingContext(
            "text", "key-1", 100, 0, 1.0D, 1_000, RequestType.STANDARD);

    @Test
    void configuredRuleWeightChangesSelectionAndExplanationMatches() {
        ModelScoringRule favorFirst = fixedRule("first_rule", 0.0D, 0.5D);
        ModelScoringRule favorSecond = fixedRule("second_rule", 0.5D, 0.0D);
        SchedulingRuleResolver resolver = mock(SchedulingRuleResolver.class);
        when(resolver.canaryBucket(any())).thenReturn(4_321);
        when(resolver.resolve(eq("first_rule"), anyDouble(), any()))
                .thenReturn(new ResolvedScoringRule(true, 1.0D, 1.0D, 1.0D, false));
        when(resolver.resolve(eq("second_rule"), anyDouble(), any()))
                .thenReturn(new ResolvedScoringRule(true, 3.0D, 3.0D, 3.0D, false));
        QuotaHealthSchedulerStrategy strategy = new QuotaHealthSchedulerStrategy(
                List.of(favorFirst, favorSecond), resolver);
        ModelInfo first = model("first", 0, null);
        ModelInfo second = model("second", 0, null);

        ModelInfo chosen = strategy.choose(List.of(first, second), quotaLedger, "key-1", context);
        SchedulingExplanation explanation = strategy.explain(
                List.of(first, second), quotaLedger, "key-1", context);

        assertThat(chosen.getId()).isEqualTo("second");
        assertThat(explanation.selectedModel()).isEqualTo("second");
        assertThat(explanation.canaryBucket()).isEqualTo(4_321);
        SchedulingExplanation.CandidateEvaluation secondEvaluation = explanation.candidates().stream()
                .filter(candidate -> "second".equals(candidate.modelId()))
                .findFirst().orElseThrow();
        assertThat(secondEvaluation.totalScore()).isEqualTo(0.5D);
        assertThat(secondEvaluation.rules()).extracting(SchedulingExplanation.RuleEvaluation::name)
                .containsExactly("first_rule", "second_rule");
        SchedulingExplanation.RuleEvaluation weighted = secondEvaluation.rules().get(1);
        assertThat(weighted.baseWeight()).isEqualTo(3.0D);
        assertThat(weighted.effectiveWeight()).isEqualTo(3.0D);
        assertThat(weighted.contribution()).isZero();
    }

    @Test
    void explanationReportsEligibilityExclusionReasons() {
        QuotaHealthSchedulerStrategy strategy = new QuotaHealthSchedulerStrategy();
        ModelInfo cooling = model("cooling", 0, LocalDateTime.now().plusMinutes(5));
        ModelInfo highPriority = model("high-priority", 5, null);
        ModelInfo eligible = model("eligible", 0, null);

        SchedulingExplanation explanation = strategy.explain(
                List.of(cooling, highPriority, eligible), quotaLedger, "key-1", context);

        assertThat(explanation.selectedModel()).isEqualTo("eligible");
        assertThat(explanation.eligibleCount()).isEqualTo(1);
        assertThat(explanation.candidateCount()).isEqualTo(3);
        assertThat(explanation.candidates()).filteredOn(candidate -> "cooling".equals(candidate.modelId()))
                .singleElement()
                .satisfies(candidate -> {
                    assertThat(candidate.eligible()).isFalse();
                    assertThat(candidate.exclusionReason()).isEqualTo("rate_limited");
                });
        assertThat(explanation.candidates()).filteredOn(candidate -> "high-priority".equals(candidate.modelId()))
                .singleElement()
                .satisfies(candidate -> assertThat(candidate.exclusionReason()).isEqualTo("priority_exceeded"));
    }

    @Test
    void chooseFailsWhenExplanationHasNoEligibleCandidate() {
        QuotaHealthSchedulerStrategy strategy = new QuotaHealthSchedulerStrategy();
        ModelInfo cooling = model("cooling", 0, LocalDateTime.now().plusMinutes(5));

        assertThatThrownBy(() -> strategy.choose(List.of(cooling), quotaLedger, "key-1", context))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(503));
    }

    private ModelScoringRule fixedRule(String name, double firstScore, double secondScore) {
        return new ModelScoringRule() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public double weight() {
                return 1.0D;
            }

            @Override
            public double score(ModelInfo model, SchedulingContext schedulingContext, int usedToday) {
                return "first".equals(model.getId()) ? firstScore : secondScore;
            }
        };
    }

    private ModelInfo model(String id, int priority, LocalDateTime rateLimitedUntil) {
        return ModelInfo.builder()
                .id(id)
                .healthScore(100.0D)
                .priority(String.valueOf(priority))
                .contextLength(2_000L)
                .inputCost(0.0D)
                .outputCost(0.0D)
                .tools(true)
                .rateLimitedUntil(rateLimitedUntil)
                .build();
    }
}
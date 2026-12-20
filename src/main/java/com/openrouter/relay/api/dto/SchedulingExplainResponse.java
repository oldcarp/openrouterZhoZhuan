package com.openrouter.relay.api.dto;

import com.openrouter.relay.scheduler.strategy.SchedulingContext;
import com.openrouter.relay.scheduler.strategy.SchedulingExplanation;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class SchedulingExplainResponse {

    private final String pool;
    private final String apiKeyId;
    private final int tokenEstimate;
    private final int priorityLimit;
    private final double requestWeight;
    private final int requiredContextTokens;
    private final String requestType;
    private final int canaryBucket;
    private final String selectedModel;
    private final int candidateCount;
    private final int eligibleCount;
    private final List<Candidate> candidates;

    public static SchedulingExplainResponse from(SchedulingExplanation explanation) {
        SchedulingContext context = explanation.context();
        return SchedulingExplainResponse.builder()
                .pool(context == null ? null : context.pool())
                .apiKeyId(context == null ? null : context.apiKeyId())
                .tokenEstimate(context == null ? 0 : context.tokenEstimate())
                .priorityLimit(context == null ? 0 : context.requiredPriority())
                .requestWeight(context == null ? 0.0D : context.requestWeight())
                .requiredContextTokens(context == null ? 0 : context.requiredContextTokens())
                .requestType(context == null || context.requestType() == null
                        ? null : context.requestType().name())
                .canaryBucket(explanation.canaryBucket())
                .selectedModel(explanation.selectedModel())
                .candidateCount(explanation.candidateCount())
                .eligibleCount(explanation.eligibleCount())
                .candidates(explanation.candidates().stream().map(Candidate::from).toList())
                .build();
    }

    @Data
    @Builder
    public static class Candidate {
        private final String modelId;
        private final boolean eligible;
        private final String exclusionReason;
        private final int usedToday;
        private final double totalScore;
        private final Double healthScore;
        private final String priority;
        private final Long contextLength;
        private final Boolean tools;
        private final List<RuleScore> rules;

        static Candidate from(SchedulingExplanation.CandidateEvaluation evaluation) {
            return Candidate.builder()
                    .modelId(evaluation.modelId())
                    .eligible(evaluation.eligible())
                    .exclusionReason(evaluation.exclusionReason())
                    .usedToday(evaluation.usedToday())
                    .totalScore(evaluation.totalScore())
                    .healthScore(evaluation.healthScore())
                    .priority(evaluation.priority())
                    .contextLength(evaluation.contextLength())
                    .tools(evaluation.tools())
                    .rules(evaluation.rules().stream().map(RuleScore::from).toList())
                    .build();
        }
    }

    @Data
    @Builder
    public static class RuleScore {
        private final String name;
        private final boolean enabled;
        private final double rawScore;
        private final double clampedScore;
        private final double baseWeight;
        private final double canaryWeight;
        private final double effectiveWeight;
        private final boolean canaryApplied;
        private final double contribution;

        static RuleScore from(SchedulingExplanation.RuleEvaluation evaluation) {
            return RuleScore.builder()
                    .name(evaluation.name())
                    .enabled(evaluation.enabled())
                    .rawScore(evaluation.rawScore())
                    .clampedScore(evaluation.clampedScore())
                    .baseWeight(evaluation.baseWeight())
                    .canaryWeight(evaluation.canaryWeight())
                    .effectiveWeight(evaluation.effectiveWeight())
                    .canaryApplied(evaluation.canaryApplied())
                    .contribution(evaluation.contribution())
                    .build();
        }
    }
}
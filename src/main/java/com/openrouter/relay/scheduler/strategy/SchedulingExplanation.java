package com.openrouter.relay.scheduler.strategy;

import java.util.List;

/**
 * 一次运行时调度解释，包含调用上下文、灰度桶、最终选择与每个候选模型的评分明细。
 */
public record SchedulingExplanation(
        SchedulingContext context,
        int canaryBucket,
        String selectedModel,
        int candidateCount,
        int eligibleCount,
        List<CandidateEvaluation> candidates
) {

    public SchedulingExplanation {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }

    public record CandidateEvaluation(
            String modelId,
            boolean eligible,
            String exclusionReason,
            int usedToday,
            double totalScore,
            Double healthScore,
            String priority,
            Long contextLength,
            Boolean tools,
            List<RuleEvaluation> rules
    ) {
        public CandidateEvaluation {
            rules = rules == null ? List.of() : List.copyOf(rules);
        }
    }

    public record RuleEvaluation(
            String name,
            boolean enabled,
            double rawScore,
            double clampedScore,
            double baseWeight,
            double canaryWeight,
            double effectiveWeight,
            boolean canaryApplied,
            double contribution
    ) {
    }
}
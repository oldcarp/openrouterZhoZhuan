package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.QuotaLedger;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class QuotaHealthSchedulerStrategy implements ExplainableSchedulerStrategy {

    private final List<ModelScoringRule> scoringRules;
    private final SchedulingRuleResolver ruleResolver;

    public QuotaHealthSchedulerStrategy() {
        this(DefaultSchedulingRules.create());
    }

    public QuotaHealthSchedulerStrategy(List<ModelScoringRule> scoringRules) {
        this(scoringRules, DefaultSchedulingRuleResolver.INSTANCE);
    }

    public QuotaHealthSchedulerStrategy(List<ModelScoringRule> scoringRules,
                                        SchedulingRuleResolver ruleResolver) {
        this.scoringRules = scoringRules == null ? List.of() : List.copyOf(scoringRules);
        this.ruleResolver = ruleResolver == null ? DefaultSchedulingRuleResolver.INSTANCE : ruleResolver;
    }

    @Override
    public ModelInfo choose(List<ModelInfo> candidates, QuotaLedger quotaLedger, String apiKeyId, int tokenEstimate) {
        return choose(candidates, quotaLedger, apiKeyId, tokenEstimate, 0, 1.0D);
    }

    @Override
    public ModelInfo choose(List<ModelInfo> candidates, QuotaLedger quotaLedger, String apiKeyId,
                            int tokenEstimate, int requiredPriority, double requestWeight) {
        SchedulingContext context = new SchedulingContext("", apiKeyId, tokenEstimate,
                requiredPriority, requestWeight, tokenEstimate, RequestType.STANDARD);
        return choose(candidates, quotaLedger, apiKeyId, context);
    }

    @Override
    public ModelInfo choose(List<ModelInfo> candidates, QuotaLedger quotaLedger, String apiKeyId,
                            SchedulingContext context) {
        SchedulingExplanation explanation = explain(candidates, quotaLedger, apiKeyId, context);
        if (explanation.selectedModel() == null) {
            throw ApiException.unavailable("当前模型池额度不足或无健康和限流可用模型");
        }
        return candidates.stream()
                .filter(model -> explanation.selectedModel().equals(model.getId()))
                .findFirst()
                .orElseThrow(() -> ApiException.unavailable("当前模型池额度不足或无健康和限流可用模型"));
    }

    @Override
    public SchedulingExplanation explain(List<ModelInfo> candidates, QuotaLedger quotaLedger, String apiKeyId,
                                         SchedulingContext context) {
        LocalDateTime now = LocalDateTime.now();
        int canaryBucket = ruleResolver.canaryBucket(context);
        List<SchedulingExplanation.CandidateEvaluation> evaluations = new ArrayList<>();
        for (ModelInfo model : candidates) {
            String exclusionReason = exclusionReason(model, quotaLedger, apiKeyId, context, now);
            if (exclusionReason != null) {
                int usedToday = "quota_exhausted".equals(exclusionReason)
                        ? quotaLedger.used(apiKeyId, model.getId()) : 0;
                evaluations.add(new SchedulingExplanation.CandidateEvaluation(
                        model.getId(), false, exclusionReason, usedToday, 0.0D,
                        model.getHealthScore(), model.getPriority(), model.getContextLength(), model.getTools(),
                        List.of()));
                continue;
            }
            int usedToday = quotaLedger.used(apiKeyId, model.getId());
            List<SchedulingExplanation.RuleEvaluation> ruleEvaluations = scoreRules(
                    model, context, usedToday);
            double totalScore = ruleEvaluations.stream()
                    .mapToDouble(SchedulingExplanation.RuleEvaluation::contribution)
                    .sum();
            evaluations.add(new SchedulingExplanation.CandidateEvaluation(
                    model.getId(), true, null, usedToday, totalScore,
                    model.getHealthScore(), model.getPriority(), model.getContextLength(), model.getTools(),
                    ruleEvaluations));
        }
        evaluations.sort(Comparator
                .comparing((SchedulingExplanation.CandidateEvaluation item) -> !item.eligible())
                .thenComparingDouble(SchedulingExplanation.CandidateEvaluation::totalScore)
                .thenComparingDouble(item -> item.healthScore() == null ? 0.0D : -item.healthScore())
                .thenComparingInt(item -> parsePriority(item.priority())));
        int eligibleCount = (int) evaluations.stream().filter(SchedulingExplanation.CandidateEvaluation::eligible).count();
        String selectedModel = evaluations.stream()
                .filter(SchedulingExplanation.CandidateEvaluation::eligible)
                .map(SchedulingExplanation.CandidateEvaluation::modelId)
                .findFirst()
                .orElse(null);
        return new SchedulingExplanation(context, canaryBucket, selectedModel,
                candidates.size(), eligibleCount, evaluations);
    }

    public List<ModelScoringRule> scoringRules() {
        return scoringRules;
    }

    private String exclusionReason(ModelInfo model, QuotaLedger quotaLedger, String apiKeyId,
                                   SchedulingContext context, LocalDateTime now) {
        if (model.getHealthScore() != null && model.getHealthScore() < 0) {
            return "unhealthy";
        }
        if (model.getRateLimitedUntil() != null && model.getRateLimitedUntil().isAfter(now)) {
            return "rate_limited";
        }
        if (model.getPriority() != null && parsePriority(model.getPriority()) > context.requiredPriority()) {
            return "priority_exceeded";
        }
        if (!quotaLedger.hasQuota(apiKeyId, model.getId(), context.tokenEstimate())) {
            return "quota_exhausted";
        }
        return null;
    }

    private List<SchedulingExplanation.RuleEvaluation> scoreRules(ModelInfo model,
                                                                  SchedulingContext context,
                                                                  int usedToday) {
        List<SchedulingExplanation.RuleEvaluation> evaluations = new ArrayList<>();
        for (ModelScoringRule rule : scoringRules) {
            ResolvedScoringRule resolved = ruleResolver.resolve(rule.name(), rule.weight(), context);
            if (resolved == null) {
                resolved = DefaultSchedulingRuleResolver.INSTANCE.resolve(rule.name(), rule.weight(), context);
            }
            double rawScore = rule.score(model, context, usedToday);
            double clampedScore = Double.isFinite(rawScore)
                    ? Math.max(0.0D, Math.min(1.0D, rawScore)) : 1.0D;
            double effectiveWeight = resolved.enabled() && Double.isFinite(resolved.effectiveWeight())
                    ? Math.max(0.0D, resolved.effectiveWeight()) : 0.0D;
            evaluations.add(new SchedulingExplanation.RuleEvaluation(
                    rule.name(), resolved.enabled(), rawScore, clampedScore,
                    resolved.baseWeight(), resolved.canaryWeight(), effectiveWeight,
                    resolved.canaryApplied(), effectiveWeight * clampedScore));
        }
        return evaluations;
    }

    private int parsePriority(String priority) {
        try {
            return Integer.parseInt(priority == null ? "99" : priority);
        } catch (NumberFormatException exception) {
            return 99;
        }
    }
}
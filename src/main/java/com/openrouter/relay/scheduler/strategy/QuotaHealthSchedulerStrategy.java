package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.QuotaLedger;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

public class QuotaHealthSchedulerStrategy implements ContextAwareSchedulerStrategy {

    private final List<ModelScoringRule> scoringRules;

    public QuotaHealthSchedulerStrategy() {
        this(DefaultSchedulingRules.create());
    }

    public QuotaHealthSchedulerStrategy(List<ModelScoringRule> scoringRules) {
        this.scoringRules = scoringRules == null ? List.of() : List.copyOf(scoringRules);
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
        LocalDateTime now = LocalDateTime.now();
        return candidates.stream()
                .filter(model -> model.getHealthScore() == null || model.getHealthScore() >= 0)
                .filter(model -> model.getRateLimitedUntil() == null || !model.getRateLimitedUntil().isAfter(now))
                .filter(model -> model.getPriority() == null
                        || parsePriority(model.getPriority()) <= context.requiredPriority())
                .filter(model -> quotaLedger.hasQuota(apiKeyId, model.getId(), context.tokenEstimate()))
                .map(model -> new ScoredModel(model, score(model, quotaLedger, apiKeyId, context)))
                .sorted(Comparator
                        .comparingDouble(ScoredModel::score)
                        .thenComparingDouble(scored -> scored.model().getHealthScore() == null
                                ? 0D : -scored.model().getHealthScore())
                        .thenComparingInt(scored -> parsePriority(scored.model().getPriority())))
                .map(ScoredModel::model)
                .findFirst()
                .orElseThrow(() -> ApiException.unavailable("当前模型池额度不足或无健康和限流可用模型"));
    }

    public List<ModelScoringRule> scoringRules() {
        return scoringRules;
    }

    private double score(ModelInfo model, QuotaLedger quotaLedger, String apiKeyId,
                         SchedulingContext context) {
        int usedToday = quotaLedger.used(apiKeyId, model.getId());
        double total = 0.0D;
        for (ModelScoringRule rule : scoringRules) {
            double value = rule.score(model, context, usedToday);
            double clamped = Math.max(0.0D, Math.min(1.0D, value));
            total += Math.max(0.0D, rule.weight()) * clamped;
        }
        return total;
    }

    private int parsePriority(String priority) {
        try {
            return Integer.parseInt(priority == null ? "99" : priority);
        } catch (NumberFormatException exception) {
            return 99;
        }
    }

    private record ScoredModel(ModelInfo model, double score) {
    }
}
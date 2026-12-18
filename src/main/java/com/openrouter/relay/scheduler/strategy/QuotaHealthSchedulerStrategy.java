package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.QuotaLedger;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

public class QuotaHealthSchedulerStrategy implements SchedulerStrategy {

    @Override
    public ModelInfo choose(List<ModelInfo> candidates, QuotaLedger quotaLedger, String apiKeyId, int tokenEstimate) {
        return choose(candidates, quotaLedger, apiKeyId, tokenEstimate, 0, 1.0D);
    }

    @Override
    public ModelInfo choose(List<ModelInfo> candidates, QuotaLedger quotaLedger, String apiKeyId,
                            int tokenEstimate, int requiredPriority, double requestWeight) {
        LocalDateTime now = LocalDateTime.now();
        List<ModelInfo> eligible = candidates.stream()
                .filter(model -> model.getHealthScore() == null || model.getHealthScore() >= 0)
                .filter(model -> model.getRateLimitedUntil() == null || !model.getRateLimitedUntil().isAfter(now))
                .filter(model -> model.getPriority() == null || parsePriority(model.getPriority()) <= requiredPriority)
                .filter(model -> quotaLedger.hasQuota(apiKeyId, model.getId(), tokenEstimate))
                .sorted(Comparator
                        .comparingDouble((ModelInfo model) -> quotaLedger.used(apiKeyId, model.getId()) * requestWeight)
                        .thenComparingDouble(model -> model.getHealthScore() == null ? 0D : -model.getHealthScore())
                        .thenComparingInt(model -> parsePriority(model.getPriority())))
                .toList();
        return eligible.stream().findFirst()
                .orElseThrow(() -> ApiException.unavailable("当前模型池额度不足或无健康和限流可用模型"));
    }

    private int parsePriority(String priority) {
        try {
            return Integer.parseInt(priority == null ? "99" : priority);
        } catch (NumberFormatException exception) {
            return 99;
        }
    }
}
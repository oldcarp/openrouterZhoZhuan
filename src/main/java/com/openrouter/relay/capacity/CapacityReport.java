package com.openrouter.relay.capacity;

import java.time.LocalDateTime;
import java.util.List;

public record CapacityReport(
        LocalDateTime generatedAt,
        int windowDays,
        long totalAttempts,
        long successes,
        long failures,
        long rateLimited,
        long regionBlocked,
        long timeouts,
        double successRate,
        double failureRate,
        double rateLimitedRate,
        double averageLatencyMillis,
        long totalTokens,
        long totalQuotaRequests,
        double averageTokensPerRequest,
        int currentConcurrency,
        int recommendedConcurrency,
        String concurrencyRecommendationReason,
        double currentTheoreticalRps,
        double currentTheoreticalRpm,
        double recommendedTheoreticalRpm,
        int currentRecentMessages,
        int recommendedRecentMessages,
        String contextRecommendationReason,
        double currentTrafficRuleWeight,
        double recommendedTrafficRuleWeight,
        String trafficRuleRecommendationReason,
        List<ModelCapacityProfile> models
) {
    public CapacityReport {
        models = models == null ? List.of() : List.copyOf(models);
    }

    public record ModelCapacityProfile(
            String modelId,
            long attempts,
            long successes,
            long failures,
            long rateLimited,
            long regionBlocked,
            long timeouts,
            double failureRate,
            double rateLimitedRate,
            double averageLatencyMillis,
            long maxLatencyMillis,
            double trafficScore,
            long usedTokens,
            long quotaRequests,
            double averageTokensPerRequest
    ) {
    }
}
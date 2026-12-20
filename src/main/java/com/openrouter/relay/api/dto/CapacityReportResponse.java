package com.openrouter.relay.api.dto;

import com.openrouter.relay.capacity.CapacityReport;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
public class CapacityReportResponse {

    private final LocalDateTime generatedAt;
    private final int windowDays;
    private final long totalAttempts;
    private final long successes;
    private final long failures;
    private final long rateLimited;
    private final long regionBlocked;
    private final long timeouts;
    private final double successRate;
    private final double failureRate;
    private final double rateLimitedRate;
    private final double averageLatencyMillis;
    private final long totalTokens;
    private final long totalQuotaRequests;
    private final double averageTokensPerRequest;
    private final int currentConcurrency;
    private final int recommendedConcurrency;
    private final String concurrencyRecommendationReason;
    private final double currentTheoreticalRps;
    private final double currentTheoreticalRpm;
    private final double recommendedTheoreticalRpm;
    private final int currentRecentMessages;
    private final int recommendedRecentMessages;
    private final String contextRecommendationReason;
    private final double currentTrafficRuleWeight;
    private final double recommendedTrafficRuleWeight;
    private final String trafficRuleRecommendationReason;
    private final List<ModelProfile> models;

    public static CapacityReportResponse from(CapacityReport report) {
        return CapacityReportResponse.builder()
                .generatedAt(report.generatedAt())
                .windowDays(report.windowDays())
                .totalAttempts(report.totalAttempts())
                .successes(report.successes())
                .failures(report.failures())
                .rateLimited(report.rateLimited())
                .regionBlocked(report.regionBlocked())
                .timeouts(report.timeouts())
                .successRate(report.successRate())
                .failureRate(report.failureRate())
                .rateLimitedRate(report.rateLimitedRate())
                .averageLatencyMillis(report.averageLatencyMillis())
                .totalTokens(report.totalTokens())
                .totalQuotaRequests(report.totalQuotaRequests())
                .averageTokensPerRequest(report.averageTokensPerRequest())
                .currentConcurrency(report.currentConcurrency())
                .recommendedConcurrency(report.recommendedConcurrency())
                .concurrencyRecommendationReason(report.concurrencyRecommendationReason())
                .currentTheoreticalRps(report.currentTheoreticalRps())
                .currentTheoreticalRpm(report.currentTheoreticalRpm())
                .recommendedTheoreticalRpm(report.recommendedTheoreticalRpm())
                .currentRecentMessages(report.currentRecentMessages())
                .recommendedRecentMessages(report.recommendedRecentMessages())
                .contextRecommendationReason(report.contextRecommendationReason())
                .currentTrafficRuleWeight(report.currentTrafficRuleWeight())
                .recommendedTrafficRuleWeight(report.recommendedTrafficRuleWeight())
                .trafficRuleRecommendationReason(report.trafficRuleRecommendationReason())
                .models(report.models().stream().map(ModelProfile::from).toList())
                .build();
    }

    @Data
    @Builder
    public static class ModelProfile {
        private final String modelId;
        private final long attempts;
        private final long successes;
        private final long failures;
        private final long rateLimited;
        private final long regionBlocked;
        private final long timeouts;
        private final double failureRate;
        private final double rateLimitedRate;
        private final double averageLatencyMillis;
        private final long maxLatencyMillis;
        private final double trafficScore;
        private final long usedTokens;
        private final long quotaRequests;
        private final double averageTokensPerRequest;

        static ModelProfile from(CapacityReport.ModelCapacityProfile profile) {
            return ModelProfile.builder()
                    .modelId(profile.modelId())
                    .attempts(profile.attempts())
                    .successes(profile.successes())
                    .failures(profile.failures())
                    .rateLimited(profile.rateLimited())
                    .regionBlocked(profile.regionBlocked())
                    .timeouts(profile.timeouts())
                    .failureRate(profile.failureRate())
                    .rateLimitedRate(profile.rateLimitedRate())
                    .averageLatencyMillis(profile.averageLatencyMillis())
                    .maxLatencyMillis(profile.maxLatencyMillis())
                    .trafficScore(profile.trafficScore())
                    .usedTokens(profile.usedTokens())
                    .quotaRequests(profile.quotaRequests())
                    .averageTokensPerRequest(profile.averageTokensPerRequest())
                    .build();
        }
    }
}
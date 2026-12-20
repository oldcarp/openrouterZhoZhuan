package com.openrouter.relay.capacity;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.quota.ledger.QuotaUsageEntity;
import com.openrouter.relay.quota.ledger.QuotaUsageRepository;
import com.openrouter.relay.scheduler.rule.SchedulingRuleService;
import com.openrouter.relay.traffic.ModelTrafficProfile;
import com.openrouter.relay.traffic.ModelTrafficStatsService;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@Service
public class CapacityAdvisorService {

    private final ModelTrafficStatsService trafficStatsService;
    private final QuotaUsageRepository quotaUsageRepository;
    private final SchedulingRuleService schedulingRuleService;
    private final RelayProperties properties;

    public CapacityAdvisorService(ModelTrafficStatsService trafficStatsService,
                                  QuotaUsageRepository quotaUsageRepository,
                                  SchedulingRuleService schedulingRuleService,
                                  RelayProperties properties) {
        this.trafficStatsService = trafficStatsService;
        this.quotaUsageRepository = quotaUsageRepository;
        this.schedulingRuleService = schedulingRuleService;
        this.properties = properties;
    }

    public CapacityReport report(int requestedDays) {
        if (requestedDays < 1 || requestedDays > 90) {
            throw ApiException.badRequest("days 必须在 1 到 90 之间");
        }
        Map<String, ModelTrafficProfile> profiles = trafficStatsService.profiles(requestedDays);
        LocalDate from = LocalDate.now().minusDays(requestedDays - 1L);
        List<QuotaUsageEntity> quotaRows = quotaUsageRepository.findByDateGreaterThanEqual(from);

        Map<String, long[]> quotaByModel = new LinkedHashMap<>();
        long totalTokens = 0L;
        long totalQuotaRequests = 0L;
        Set<String> modelIds = new TreeSet<>(profiles.keySet());
        for (QuotaUsageEntity row : quotaRows) {
            modelIds.add(row.getModelId());
            long[] values = quotaByModel.computeIfAbsent(row.getModelId(), key -> new long[2]);
            values[0] += Math.max(0, row.getUsedTokens());
            values[1] += Math.max(0, row.getRequestWindowUsed());
            totalTokens += Math.max(0, row.getUsedTokens());
            totalQuotaRequests += Math.max(0, row.getRequestWindowUsed());
        }

        ModelTrafficProfile overall = ModelTrafficProfile.EMPTY;
        List<CapacityReport.ModelCapacityProfile> models = new ArrayList<>();
        for (String modelId : modelIds) {
            ModelTrafficProfile profile = profiles.getOrDefault(modelId, ModelTrafficProfile.EMPTY);
            overall = overall.plus(profile);
            long[] quota = quotaByModel.getOrDefault(modelId, new long[2]);
            models.add(new CapacityReport.ModelCapacityProfile(
                    modelId,
                    profile.attempts(), profile.successes(), profile.failures(),
                    profile.rateLimited(), profile.regionBlocked(), profile.timeouts(),
                    round4(profile.failureRate()), round4(profile.rateLimitedRate()),
                    round4(profile.averageLatencyMillis()), profile.maxLatencyMillis(),
                    round4(trafficStatsService.score(profile)),
                    quota[0], quota[1], quota[1] == 0 ? 0.0D : round4((double) quota[0] / quota[1])
            ));
        }
        models.sort(Comparator.comparingLong(CapacityReport.ModelCapacityProfile::attempts).reversed()
                .thenComparing(Comparator.comparingLong(CapacityReport.ModelCapacityProfile::usedTokens).reversed())
                .thenComparing(CapacityReport.ModelCapacityProfile::modelId));

        int minSamples = Math.max(1, properties.getTraffic().getMinSamples());
        long latencyTarget = Math.max(1L, properties.getTraffic().getLatencyTargetMillis());
        int currentConcurrency = Math.max(1, properties.getUpstreamConcurrency().getMaxRequests());
        int maxConcurrency = Math.max(currentConcurrency, properties.getCapacity().getMaxRecommendedConcurrency());
        int recommendedConcurrency = currentConcurrency;
        String concurrencyReason;
        if (overall.attempts() < minSamples) {
            concurrencyReason = "insufficient_traffic_samples";
        } else if (overall.rateLimitedRate() >= 0.05D || overall.failureRate() >= 0.20D) {
            recommendedConcurrency = Math.max(1, currentConcurrency - 1);
            concurrencyReason = "upstream_pressure";
        } else if (overall.rateLimitedRate() <= 0.01D && overall.failureRate() <= 0.05D
                && overall.averageLatencyMillis() <= latencyTarget * 0.8D
                && currentConcurrency < maxConcurrency) {
            recommendedConcurrency = currentConcurrency + 1;
            concurrencyReason = "capacity_headroom";
        } else {
            concurrencyReason = "stable";
        }

        int currentRecentMessages = Math.max(1, properties.getContext().getRecentMessages());
        int maxMessages = Math.max(currentRecentMessages, properties.getSession().getMaxMessages());
        int targetTokens = Math.max(1, properties.getCapacity().getTargetTokensPerRequest());
        int recommendedRecentMessages = currentRecentMessages;
        String contextReason;
        double averageTokensPerRequest = totalQuotaRequests == 0
                ? 0.0D : (double) totalTokens / totalQuotaRequests;
        if (totalQuotaRequests < minSamples) {
            contextReason = "insufficient_token_samples";
        } else if (averageTokensPerRequest > targetTokens * 1.2D && currentRecentMessages > 2) {
            recommendedRecentMessages = Math.max(2, currentRecentMessages - 2);
            contextReason = "reduce_context_cost";
        } else if (averageTokensPerRequest < targetTokens * 0.5D && currentRecentMessages < maxMessages) {
            recommendedRecentMessages = Math.min(maxMessages, currentRecentMessages + 2);
            contextReason = "increase_context_capacity";
        } else {
            contextReason = "stable";
        }

        double currentTrafficWeight = schedulingRuleService.get("traffic_performance").baseWeight();
        double recommendedTrafficWeight = currentTrafficWeight;
        String trafficRuleReason;
        if (overall.attempts() < minSamples) {
            trafficRuleReason = "insufficient_traffic_samples";
        } else if (overall.rateLimitedRate() >= 0.05D || overall.failureRate() >= 0.20D) {
            recommendedTrafficWeight = Math.min(5.0D, Math.max(1.5D, currentTrafficWeight + 0.5D));
            trafficRuleReason = "increase_traffic_weight";
        } else if (overall.rateLimitedRate() <= 0.01D && overall.failureRate() <= 0.05D) {
            recommendedTrafficWeight = Math.min(currentTrafficWeight, 1.0D);
            trafficRuleReason = recommendedTrafficWeight == currentTrafficWeight ? "stable" : "healthy_traffic";
        } else {
            trafficRuleReason = "stable";
        }

        double avgLatencySeconds = overall.averageLatencyMillis() / 1000.0D;
        double currentRps = avgLatencySeconds > 0.0D ? currentConcurrency / avgLatencySeconds : 0.0D;
        double recommendedRps = avgLatencySeconds > 0.0D ? recommendedConcurrency / avgLatencySeconds : 0.0D;
        return new CapacityReport(
                LocalDateTime.now(), requestedDays,
                overall.attempts(), overall.successes(), overall.failures(), overall.rateLimited(),
                overall.regionBlocked(), overall.timeouts(),
                round4(overall.successRate()), round4(overall.failureRate()), round4(overall.rateLimitedRate()),
                round4(overall.averageLatencyMillis()), totalTokens, totalQuotaRequests,
                round4(averageTokensPerRequest),
                currentConcurrency, recommendedConcurrency, concurrencyReason,
                round4(currentRps), round4(currentRps * 60.0D), round4(recommendedRps * 60.0D),
                currentRecentMessages, recommendedRecentMessages, contextReason,
                round4(currentTrafficWeight), round4(recommendedTrafficWeight), trafficRuleReason,
                models
        );
    }

    private double round4(double value) {
        if (!Double.isFinite(value)) {
            return 0.0D;
        }
        return Math.round(value * 10_000.0D) / 10_000.0D;
    }
}
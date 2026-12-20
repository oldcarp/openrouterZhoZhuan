package com.openrouter.relay.governance;

import com.openrouter.relay.capacity.CapacityForecastReport;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record GovernanceTrendReport(
        LocalDateTime generatedAt,
        int days,
        LocalDate currentPeriodStart,
        LocalDate currentPeriodEnd,
        List<DailyPoint> currentPeriod,
        List<DailyPoint> previousPeriod,
        List<TrendComparison> comparisons,
        List<RetentionRecommendation> retentionRecommendations,
        CapacityForecastReport capacityForecast
) {
    public GovernanceTrendReport {
        currentPeriod = currentPeriod == null ? List.of() : List.copyOf(currentPeriod);
        previousPeriod = previousPeriod == null ? List.of() : List.copyOf(previousPeriod);
        comparisons = comparisons == null ? List.of() : List.copyOf(comparisons);
        retentionRecommendations = retentionRecommendations == null ? List.of() : List.copyOf(retentionRecommendations);
    }

    public record DailyPoint(
            LocalDate date,
            long auditCount,
            long switchCount,
            long trafficAttempts,
            long trafficFailures,
            long trafficRateLimited,
            long trafficTokens,
            long quotaRequests,
            long operationalRequests,
            long operationalFailures,
            long operationalQueueRejected,
            long operationalSwitches,
            long eventTotal,
            long eventFailed,
            long archivedCount
    ) {
    }

    public record TrendComparison(
            String metric,
            long currentTotal,
            long previousTotal,
            double changeRate,
            String direction
    ) {
    }

    public record RetentionRecommendation(
            String dataset,
            int currentRetentionDays,
            int recommendedRetentionDays,
            long totalRows,
            long eligibleRows,
            double eligibleShare,
            String action,
            String reason,
            String safetyNote
    ) {
    }
}
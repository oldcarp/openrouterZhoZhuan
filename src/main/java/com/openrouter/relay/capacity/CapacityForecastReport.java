package com.openrouter.relay.capacity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record CapacityForecastReport(
        LocalDateTime generatedAt,
        int historyDays,
        int horizonDays,
        String confidence,
        long historyAttempts,
        long historyTokens,
        double averageDailyAttempts,
        double averageDailyTokens,
        double dailyAttemptSlope,
        double dailyTokenSlope,
        long projectedAttempts,
        long projectedTokens,
        double projectedGrowthRate,
        int currentConcurrency,
        int recommendedConcurrency,
        int projectedConcurrency,
        String concurrencyRisk,
        List<ForecastDay> dailyForecast,
        List<ForecastBreakdown> breakdowns,
        List<String> notes
) {
    public CapacityForecastReport {
        dailyForecast = dailyForecast == null ? List.of() : List.copyOf(dailyForecast);
        breakdowns = breakdowns == null ? List.of() : List.copyOf(breakdowns);
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    public record ForecastDay(
            int dayOffset,
            LocalDate date,
            long projectedAttempts,
            long projectedTokens
    ) {
    }

    public record ForecastBreakdown(
            String pool,
            String requestType,
            long attempts,
            double successRate,
            double rateLimitedRate,
            double averageLatencyMillis,
            double share
    ) {
    }
}
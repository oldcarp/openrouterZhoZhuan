package com.openrouter.relay.capacity;

import java.time.LocalDateTime;
import java.util.List;

public record CapacityHourlyReport(
        LocalDateTime generatedAt,
        int historyDays,
        int horizonHours,
        String confidence,
        long totalAttempts,
        long totalSuccesses,
        long totalFailures,
        long totalRateLimited,
        long totalRegionBlocked,
        long totalTimeouts,
        double successRate,
        double failureRate,
        double rateLimitRate,
        double averageLatencyMillis,
        int observedHours,
        LocalDateTime peakHourStart,
        long peakHourlyAttempts,
        Integer peakHourOfDay,
        List<HourlyPoint> hourlySeries,
        List<TimeOfDayProfile> timeOfDayProfile,
        List<HourlyForecast> hourlyForecast,
        List<String> notes
) {
    public CapacityHourlyReport {
        hourlySeries = hourlySeries == null ? List.of() : List.copyOf(hourlySeries);
        timeOfDayProfile = timeOfDayProfile == null ? List.of() : List.copyOf(timeOfDayProfile);
        hourlyForecast = hourlyForecast == null ? List.of() : List.copyOf(hourlyForecast);
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    public record HourlyPoint(
            LocalDateTime hourStart,
            long attempts,
            double successRate,
            double rateLimitRate,
            double averageLatencyMillis
    ) {
    }

    public record TimeOfDayProfile(
            int hourOfDay,
            int sampleCount,
            long totalAttempts,
            double averageAttempts,
            double standardDeviation,
            double successRate,
            double rateLimitRate,
            double averageLatencyMillis
    ) {
    }

    public record HourlyForecast(
            int hourOffset,
            LocalDateTime hourStart,
            int hourOfDay,
            int sampleCount,
            long projectedAttempts,
            long lowerAttempts,
            long upperAttempts,
            double standardDeviation,
            String confidence
    ) {
    }
}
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
        List<String> notes,
        long totalPromptTokens,
        long totalCompletionTokens,
        long totalTokens,
        long usageSamples,
        double totalCostUsd,
        double averageCostPerRequestUsd,
        double tokenCoverageRate,
        double latencyP50Millis,
        double latencyP90Millis,
        double latencyP95Millis,
        double latencyP99Millis,
        List<ForecastIntervalCalibration> intervalCalibrations
) {
    public CapacityHourlyReport {
        hourlySeries = hourlySeries == null ? List.of() : List.copyOf(hourlySeries);
        timeOfDayProfile = timeOfDayProfile == null ? List.of() : List.copyOf(timeOfDayProfile);
        hourlyForecast = hourlyForecast == null ? List.of() : List.copyOf(hourlyForecast);
        notes = notes == null ? List.of() : List.copyOf(notes);
        intervalCalibrations = intervalCalibrations == null ? List.of() : List.copyOf(intervalCalibrations);
    }

    public CapacityHourlyReport(LocalDateTime generatedAt, int historyDays, int horizonHours,
                                String confidence, long totalAttempts, long totalSuccesses,
                                long totalFailures, long totalRateLimited, long totalRegionBlocked,
                                long totalTimeouts, double successRate, double failureRate,
                                double rateLimitRate, double averageLatencyMillis, int observedHours,
                                LocalDateTime peakHourStart, long peakHourlyAttempts,
                                Integer peakHourOfDay, List<HourlyPoint> hourlySeries,
                                List<TimeOfDayProfile> timeOfDayProfile,
                                List<HourlyForecast> hourlyForecast, List<String> notes) {
        this(generatedAt, historyDays, horizonHours, confidence, totalAttempts, totalSuccesses,
                totalFailures, totalRateLimited, totalRegionBlocked, totalTimeouts, successRate,
                failureRate, rateLimitRate, averageLatencyMillis, observedHours, peakHourStart,
                peakHourlyAttempts, peakHourOfDay, hourlySeries, timeOfDayProfile, hourlyForecast,
                notes, 0L, 0L, 0L, 0L, 0.0D, 0.0D, 0.0D,
                0.0D, 0.0D, 0.0D, 0.0D, List.of());
    }

    public record HourlyPoint(
            LocalDateTime hourStart,
            long attempts,
            double successRate,
            double rateLimitRate,
            double averageLatencyMillis,
            long promptTokens,
            long completionTokens,
            long totalTokens,
            long usageSamples,
            double costUsd,
            double latencyP50Millis,
            double latencyP90Millis,
            double latencyP95Millis,
            double latencyP99Millis
    ) {
        public HourlyPoint(LocalDateTime hourStart, long attempts, double successRate,
                           double rateLimitRate, double averageLatencyMillis) {
            this(hourStart, attempts, successRate, rateLimitRate, averageLatencyMillis,
                    0L, 0L, 0L, 0L, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D);
        }
    }

    public record TimeOfDayProfile(
            int hourOfDay,
            int sampleCount,
            long totalAttempts,
            double averageAttempts,
            double standardDeviation,
            double successRate,
            double rateLimitRate,
            double averageLatencyMillis,
            long totalPromptTokens,
            long totalCompletionTokens,
            long totalTokens,
            long usageSamples,
            double averageTokens,
            double standardDeviationTokens,
            double totalCostUsd,
            double averageCostUsd,
            double standardDeviationCostUsd,
            double tokenCoverageRate,
            double latencyP50Millis,
            double latencyP90Millis,
            double latencyP95Millis,
            double latencyP99Millis
    ) {
        public TimeOfDayProfile(int hourOfDay, int sampleCount, long totalAttempts,
                                double averageAttempts, double standardDeviation,
                                double successRate, double rateLimitRate,
                                double averageLatencyMillis) {
            this(hourOfDay, sampleCount, totalAttempts, averageAttempts, standardDeviation,
                    successRate, rateLimitRate, averageLatencyMillis, 0L, 0L, 0L, 0L,
                    0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D);
        }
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
            String confidence,
            long projectedTokens,
            long lowerTokens,
            long upperTokens,
            double projectedCostUsd,
            double lowerCostUsd,
            double upperCostUsd,
            double intervalMultiplier,
            String intervalMethod
    ) {
        public HourlyForecast(int hourOffset, LocalDateTime hourStart, int hourOfDay,
                              int sampleCount, long projectedAttempts, long lowerAttempts,
                              long upperAttempts, double standardDeviation, String confidence) {
            this(hourOffset, hourStart, hourOfDay, sampleCount, projectedAttempts,
                    lowerAttempts, upperAttempts, standardDeviation, confidence,
                    0L, 0L, 0L, 0.0D, 0.0D, 0.0D, 1.0D, "default");
        }
    }

    public record ForecastIntervalCalibration(
            String metric,
            String method,
            double targetCoverage,
            double defaultZ,
            double calibratedZ,
            double intervalMultiplier,
            int historicalHours,
            int residualSamples,
            boolean calibrated,
            boolean widened,
            String note
    ) {
    }
}
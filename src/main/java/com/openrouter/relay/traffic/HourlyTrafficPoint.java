package com.openrouter.relay.traffic;

import java.time.LocalDateTime;

public record HourlyTrafficPoint(
        LocalDateTime hourStart,
        long attempts,
        long successes,
        long failures,
        long rateLimited,
        long regionBlocked,
        long timeouts,
        long totalLatencyMillis,
        long maxLatencyMillis,
        long promptTokens,
        long completionTokens,
        long totalTokens,
        long usageSamples,
        double totalCostUsd,
        HourlyLatencyHistogram latencyHistogram
) {
    public HourlyTrafficPoint {
        latencyHistogram = latencyHistogram == null ? HourlyLatencyHistogram.EMPTY : latencyHistogram;
    }

    public HourlyTrafficPoint(LocalDateTime hourStart, long attempts, long successes, long failures,
                              long rateLimited, long regionBlocked, long timeouts, long totalLatencyMillis) {
        this(hourStart, attempts, successes, failures, rateLimited, regionBlocked, timeouts,
                totalLatencyMillis, 0L, 0L, 0L, 0L, 0L, 0.0D, HourlyLatencyHistogram.EMPTY);
    }

    public HourlyTrafficPoint plus(HourlyTrafficPoint other) {
        if (other == null) {
            return this;
        }
        return new HourlyTrafficPoint(hourStart,
                attempts + other.attempts,
                successes + other.successes,
                failures + other.failures,
                rateLimited + other.rateLimited,
                regionBlocked + other.regionBlocked,
                timeouts + other.timeouts,
                totalLatencyMillis + other.totalLatencyMillis,
                Math.max(maxLatencyMillis, other.maxLatencyMillis),
                promptTokens + other.promptTokens,
                completionTokens + other.completionTokens,
                totalTokens + other.totalTokens,
                usageSamples + other.usageSamples,
                totalCostUsd + other.totalCostUsd,
                latencyHistogram.plus(other.latencyHistogram));
    }
}

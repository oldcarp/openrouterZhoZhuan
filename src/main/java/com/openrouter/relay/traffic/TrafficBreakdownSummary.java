package com.openrouter.relay.traffic;

public record TrafficBreakdownSummary(
        String pool,
        String requestType,
        long attempts,
        long successes,
        long failures,
        long rateLimited,
        long regionBlocked,
        long timeouts,
        long totalLatencyMillis,
        long maxLatencyMillis,
        double successRate,
        double rateLimitedRate,
        double averageLatencyMillis
) {
}
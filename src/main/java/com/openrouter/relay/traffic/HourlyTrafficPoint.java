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
        long totalLatencyMillis
) {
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
                totalLatencyMillis + other.totalLatencyMillis);
    }
}
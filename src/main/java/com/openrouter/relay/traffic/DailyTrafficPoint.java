package com.openrouter.relay.traffic;

import java.time.LocalDate;

public record DailyTrafficPoint(
        LocalDate date,
        long attempts,
        long successes,
        long failures,
        long rateLimited,
        long regionBlocked,
        long timeouts,
        long totalLatencyMillis
) {
    public static DailyTrafficPoint empty(LocalDate date) {
        return new DailyTrafficPoint(date, 0, 0, 0, 0, 0, 0, 0);
    }

    public DailyTrafficPoint plus(DailyTrafficPoint other) {
        return new DailyTrafficPoint(
                date,
                attempts + other.attempts,
                successes + other.successes,
                failures + other.failures,
                rateLimited + other.rateLimited,
                regionBlocked + other.regionBlocked,
                timeouts + other.timeouts,
                totalLatencyMillis + other.totalLatencyMillis
        );
    }
}
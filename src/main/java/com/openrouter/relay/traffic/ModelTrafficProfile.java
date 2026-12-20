package com.openrouter.relay.traffic;

public record ModelTrafficProfile(
        long attempts,
        long successes,
        long failures,
        long rateLimited,
        long regionBlocked,
        long timeouts,
        long totalLatencyMillis,
        long maxLatencyMillis
) {
    public static final ModelTrafficProfile EMPTY =
            new ModelTrafficProfile(0, 0, 0, 0, 0, 0, 0, 0);

    public double successRate() {
        return attempts == 0 ? 0.0D : (double) successes / attempts;
    }

    public double failureRate() {
        return attempts == 0 ? 0.0D : (double) failures / attempts;
    }

    public double rateLimitedRate() {
        return attempts == 0 ? 0.0D : (double) rateLimited / attempts;
    }

    public double regionBlockedRate() {
        return attempts == 0 ? 0.0D : (double) regionBlocked / attempts;
    }

    public double timeoutRate() {
        return attempts == 0 ? 0.0D : (double) timeouts / attempts;
    }

    public double averageLatencyMillis() {
        return attempts == 0 ? 0.0D : (double) totalLatencyMillis / attempts;
    }

    public ModelTrafficProfile plus(ModelTrafficProfile other) {
        if (other == null) {
            return this;
        }
        return new ModelTrafficProfile(
                attempts + other.attempts,
                successes + other.successes,
                failures + other.failures,
                rateLimited + other.rateLimited,
                regionBlocked + other.regionBlocked,
                timeouts + other.timeouts,
                totalLatencyMillis + other.totalLatencyMillis,
                Math.max(maxLatencyMillis, other.maxLatencyMillis)
        );
    }
}
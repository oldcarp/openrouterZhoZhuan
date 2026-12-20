package com.openrouter.relay.operations;

public record OperationalMetricsSummary(
        int windowDays,
        long entryRequests,
        long rateLimited,
        long queueRejected,
        long chatRequests,
        long chatFailures,
        long upstreamAttempts,
        long upstreamFailures,
        long switches,
        long cooldowns,
        long backoffs
) {
    public double entryRateLimitRate() {
        return entryRequests == 0 ? 0.0D : (double) rateLimited / entryRequests;
    }

    public double queueRejectionRate() {
        long denominator = upstreamAttempts + queueRejected;
        return denominator == 0 ? 0.0D : (double) queueRejected / denominator;
    }

    public double chatFailureRate() {
        return chatRequests == 0 ? 0.0D : (double) chatFailures / chatRequests;
    }

    public double upstreamErrorRate() {
        return upstreamAttempts == 0 ? 0.0D : (double) upstreamFailures / upstreamAttempts;
    }

    public double upstream429Rate() {
        return upstreamAttempts == 0 ? 0.0D : (double) cooldowns / upstreamAttempts;
    }

    public double switchRate() {
        return chatRequests == 0 ? 0.0D : (double) switches / chatRequests;
    }
}
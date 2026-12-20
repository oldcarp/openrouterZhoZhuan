package com.openrouter.relay.scheduler.strategy;

public record SchedulingContext(
        String pool,
        String apiKeyId,
        int tokenEstimate,
        int requiredPriority,
        double requestWeight,
        int requiredContextTokens,
        RequestType requestType
) {
}
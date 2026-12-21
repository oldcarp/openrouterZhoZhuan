package com.openrouter.relay.calibration;

public record CalibrationExperimentComparison(
        String fromId,
        String toId,
        String fromMode,
        String toMode,
        String fromParameter,
        String toParameter,
        String fromStatus,
        String toStatus,
        String fromOutcome,
        String toOutcome,
        boolean comparable,
        VariantDelta controlDelta,
        VariantDelta treatmentDelta,
        VariantDelta observationDelta,
        EffectComparison fromEffect,
        EffectComparison toEffect
) {
    public record VariantDelta(
            long attemptsDelta,
            long successesDelta,
            long failuresDelta,
            long rateLimitedDelta,
            double successRateDelta,
            double failureRateDelta,
            double rateLimitRateDelta,
            double averageLatencyMillisDelta
    ) {
    }

    public record EffectComparison(
            boolean eligibleForReview,
            double treatmentMinusControlSuccessRate,
            double treatmentMinusControlFailureRate,
            double treatmentMinusControlRateLimitRate,
            double treatmentToControlLatencyRatio
    ) {
    }
}

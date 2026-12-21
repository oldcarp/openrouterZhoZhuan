package com.openrouter.relay.calibration;

import java.time.LocalDateTime;

public record CalibrationExperimentPlanSpec(
        String mode,
        String parameter,
        Double candidateValue,
        Integer canaryPercent,
        Integer durationMinutes,
        Integer minSamples,
        String notes,
        Boolean stopWhenMinSamplesReached,
        Boolean stopOnActiveAlert,
        Double maxFailureRateIncrease,
        Double maxRateLimitRateIncrease,
        Double maxAbsoluteFailureRate,
        Double maxAbsoluteRateLimitRate,
        Double maxLatencyIncreaseRatio,
        LocalDateTime scheduledAt
) {
}

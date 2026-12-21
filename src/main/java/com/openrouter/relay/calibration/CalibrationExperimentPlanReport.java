package com.openrouter.relay.calibration;

import java.time.LocalDateTime;

public record CalibrationExperimentPlanReport(
        String id,
        String mode,
        String parameter,
        String candidateValue,
        int canaryPercent,
        int durationMinutes,
        int minSamples,
        String notes,
        boolean stopOnActiveAlert,
        boolean stopWhenMinSamplesReached,
        Double maxFailureRateIncrease,
        Double maxRateLimitRateIncrease,
        Double maxAbsoluteFailureRate,
        Double maxAbsoluteRateLimitRate,
        Double maxLatencyIncreaseRatio,
        LocalDateTime scheduledAt,
        boolean enabled,
        String status,
        String experimentId,
        String lastError,
        String createdBy,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime endedAt,
        LocalDateTime updatedAt,
        CalibrationExperimentReport experiment
) {
}

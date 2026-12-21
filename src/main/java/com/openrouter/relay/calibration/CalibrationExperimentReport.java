package com.openrouter.relay.calibration;

import java.time.LocalDateTime;

public record CalibrationExperimentReport(
        String id,
        String mode,
        String parameter,
        String targetRule,
        String baselineValue,
        String candidateValue,
        int canaryPercent,
        int durationMinutes,
        int minSamples,
        String status,
        String outcome,
        String decisionReason,
        boolean canaryActive,
        String createdBy,
        String notes,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime endsAt,
        LocalDateTime endedAt,
        LocalDateTime promotedAt,
        CalibrationExperimentMetrics metrics,
        Guardrails guardrails,
        String planId,
        boolean stopOnActiveAlert,
        boolean stopWhenMinSamplesReached
) {
    public CalibrationExperimentReport(String id, String mode, String parameter, String targetRule,
                                       String baselineValue, String candidateValue, int canaryPercent,
                                       int durationMinutes, int minSamples, String status, String outcome,
                                       String decisionReason, boolean canaryActive, String createdBy,
                                       String notes, LocalDateTime createdAt, LocalDateTime startedAt,
                                       LocalDateTime endsAt, LocalDateTime endedAt, LocalDateTime promotedAt,
                                       CalibrationExperimentMetrics metrics, Guardrails guardrails) {
        this(id, mode, parameter, targetRule, baselineValue, candidateValue, canaryPercent,
                durationMinutes, minSamples, status, outcome, decisionReason, canaryActive,
                createdBy, notes, createdAt, startedAt, endsAt, endedAt, promotedAt, metrics,
                guardrails, null, true, false);
    }

    public record Guardrails(
            int guardrailMinSamples,
            double maxFailureRateIncrease,
            double maxRateLimitRateIncrease,
            double maxAbsoluteFailureRate,
            double maxAbsoluteRateLimitRate,
            double maxLatencyIncreaseRatio
    ) {
    }
}

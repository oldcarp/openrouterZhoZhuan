package com.openrouter.relay.api.dto;

import com.openrouter.relay.calibration.CalibrationExperimentPlanReport;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class CalibrationExperimentPlanResponse {
    private final String id;
    private final String mode;
    private final String parameter;
    private final String candidateValue;
    private final int canaryPercent;
    private final int durationMinutes;
    private final int minSamples;
    private final String notes;
    private final boolean stopOnActiveAlert;
    private final boolean stopWhenMinSamplesReached;
    private final Double maxFailureRateIncrease;
    private final Double maxRateLimitRateIncrease;
    private final Double maxAbsoluteFailureRate;
    private final Double maxAbsoluteRateLimitRate;
    private final Double maxLatencyIncreaseRatio;
    private final LocalDateTime scheduledAt;
    private final boolean enabled;
    private final String status;
    private final String experimentId;
    private final String lastError;
    private final String createdBy;
    private final LocalDateTime createdAt;
    private final LocalDateTime startedAt;
    private final LocalDateTime endedAt;
    private final LocalDateTime updatedAt;
    private final CalibrationExperimentResponse experiment;

    public static CalibrationExperimentPlanResponse from(CalibrationExperimentPlanReport report) {
        return CalibrationExperimentPlanResponse.builder()
                .id(report.id())
                .mode(report.mode())
                .parameter(report.parameter())
                .candidateValue(report.candidateValue())
                .canaryPercent(report.canaryPercent())
                .durationMinutes(report.durationMinutes())
                .minSamples(report.minSamples())
                .notes(report.notes())
                .stopOnActiveAlert(report.stopOnActiveAlert())
                .stopWhenMinSamplesReached(report.stopWhenMinSamplesReached())
                .maxFailureRateIncrease(report.maxFailureRateIncrease())
                .maxRateLimitRateIncrease(report.maxRateLimitRateIncrease())
                .maxAbsoluteFailureRate(report.maxAbsoluteFailureRate())
                .maxAbsoluteRateLimitRate(report.maxAbsoluteRateLimitRate())
                .maxLatencyIncreaseRatio(report.maxLatencyIncreaseRatio())
                .scheduledAt(report.scheduledAt())
                .enabled(report.enabled())
                .status(report.status())
                .experimentId(report.experimentId())
                .lastError(report.lastError())
                .createdBy(report.createdBy())
                .createdAt(report.createdAt())
                .startedAt(report.startedAt())
                .endedAt(report.endedAt())
                .updatedAt(report.updatedAt())
                .experiment(report.experiment() == null
                        ? null : CalibrationExperimentResponse.from(report.experiment()))
                .build();
    }
}

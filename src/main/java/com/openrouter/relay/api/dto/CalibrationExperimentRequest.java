package com.openrouter.relay.api.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class CalibrationExperimentRequest {
    private String mode;
    private String parameter;
    private Double candidateValue;
    private Integer canaryPercent;
    private Integer durationMinutes;
    private Integer minSamples;
    private String notes;
    private Boolean stopWhenMinSamplesReached;
    private Boolean stopOnActiveAlert;
    private Double maxFailureRateIncrease;
    private Double maxRateLimitRateIncrease;
    private Double maxAbsoluteFailureRate;
    private Double maxAbsoluteRateLimitRate;
    private Double maxLatencyIncreaseRatio;
}

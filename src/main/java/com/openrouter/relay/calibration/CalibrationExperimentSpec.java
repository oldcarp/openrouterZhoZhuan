package com.openrouter.relay.calibration;

public record CalibrationExperimentSpec(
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
        Double maxLatencyIncreaseRatio
) {
    public CalibrationExperimentSpec(String mode, String parameter, Double candidateValue,
                                     Integer canaryPercent, Integer durationMinutes,
                                     Integer minSamples, String notes) {
        this(mode, parameter, candidateValue, canaryPercent, durationMinutes, minSamples, notes,
                null, null, null, null, null, null, null);
    }
}

package com.openrouter.relay.calibration;

public record CalibrationExperimentSpec(
        String mode,
        String parameter,
        Double candidateValue,
        Integer canaryPercent,
        Integer durationMinutes,
        Integer minSamples,
        String notes
) {
}
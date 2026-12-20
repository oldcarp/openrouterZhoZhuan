package com.openrouter.relay.calibration;

public record CalibrationExperimentEvaluation(
        CalibrationExperimentReport report,
        boolean changed,
        String transitionAction
) {
}
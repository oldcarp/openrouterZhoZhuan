package com.openrouter.relay.calibration;

public record CalibrationRecommendation(
        String parameter,
        String currentValue,
        String recommendedValue,
        String unit,
        boolean changeRecommended,
        String confidence,
        String reason,
        String evidence,
        String applyMode,
        String safetyNote
) {
}
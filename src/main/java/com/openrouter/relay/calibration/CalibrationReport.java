package com.openrouter.relay.calibration;

import com.openrouter.relay.operations.OperationalEventSummary;
import com.openrouter.relay.operations.OperationalMetricsSummary;

import java.time.LocalDateTime;
import java.util.List;

public record CalibrationReport(
        LocalDateTime generatedAt,
        int windowDays,
        int minimumSamples,
        OperationalMetricsSummary operationalMetrics,
        OperationalEventSummary operationalEvents,
        int activeAlerts,
        long governanceDatasetCount,
        long governanceTotalRows,
        long governanceEligibleRows,
        List<String> warnings,
        List<CalibrationRecommendation> recommendations
) {
    public CalibrationReport {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        recommendations = recommendations == null ? List.of() : List.copyOf(recommendations);
    }
}
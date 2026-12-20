package com.openrouter.relay.api.dto;

import com.openrouter.relay.calibration.CalibrationRecommendation;
import com.openrouter.relay.calibration.CalibrationReport;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
public class CalibrationReportResponse {
    private final LocalDateTime generatedAt;
    private final int windowDays;
    private final int minimumSamples;
    private final OperationalMetricsSummaryResponse operationalMetrics;
    private final OperationalEventSummaryResponse operationalEvents;
    private final int activeAlerts;
    private final long governanceDatasetCount;
    private final long governanceTotalRows;
    private final long governanceEligibleRows;
    private final List<String> warnings;
    private final List<Recommendation> recommendations;

    public static CalibrationReportResponse from(CalibrationReport report) {
        return CalibrationReportResponse.builder()
                .generatedAt(report.generatedAt())
                .windowDays(report.windowDays())
                .minimumSamples(report.minimumSamples())
                .operationalMetrics(OperationalMetricsSummaryResponse.from(report.operationalMetrics()))
                .operationalEvents(OperationalEventSummaryResponse.from(report.operationalEvents()))
                .activeAlerts(report.activeAlerts())
                .governanceDatasetCount(report.governanceDatasetCount())
                .governanceTotalRows(report.governanceTotalRows())
                .governanceEligibleRows(report.governanceEligibleRows())
                .warnings(report.warnings())
                .recommendations(report.recommendations().stream().map(Recommendation::from).toList())
                .build();
    }

    @Data
    @Builder
    public static class Recommendation {
        private final String parameter;
        private final String currentValue;
        private final String recommendedValue;
        private final String unit;
        private final boolean changeRecommended;
        private final String confidence;
        private final String reason;
        private final String evidence;
        private final String applyMode;
        private final String safetyNote;

        static Recommendation from(CalibrationRecommendation recommendation) {
            return Recommendation.builder()
                    .parameter(recommendation.parameter())
                    .currentValue(recommendation.currentValue())
                    .recommendedValue(recommendation.recommendedValue())
                    .unit(recommendation.unit())
                    .changeRecommended(recommendation.changeRecommended())
                    .confidence(recommendation.confidence())
                    .reason(recommendation.reason())
                    .evidence(recommendation.evidence())
                    .applyMode(recommendation.applyMode())
                    .safetyNote(recommendation.safetyNote())
                    .build();
        }
    }
}
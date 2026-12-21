package com.openrouter.relay.api.dto;

import com.openrouter.relay.calibration.CalibrationExperimentMetrics;
import com.openrouter.relay.calibration.CalibrationExperimentReport;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class CalibrationExperimentResponse {
    private final String id;
    private final String mode;
    private final String parameter;
    private final String targetRule;
    private final String baselineValue;
    private final String candidateValue;
    private final int canaryPercent;
    private final int durationMinutes;
    private final int minSamples;
    private final String status;
    private final String outcome;
    private final String decisionReason;
    private final boolean canaryActive;
    private final String createdBy;
    private final String notes;
    private final LocalDateTime createdAt;
    private final LocalDateTime startedAt;
    private final LocalDateTime endsAt;
    private final LocalDateTime endedAt;
    private final LocalDateTime promotedAt;
    private final String planId;
    private final boolean stopOnActiveAlert;
    private final boolean stopWhenMinSamplesReached;
    private final MetricsResponse metrics;
    private final GuardrailsResponse guardrails;

    public static CalibrationExperimentResponse from(CalibrationExperimentReport report) {
        return CalibrationExperimentResponse.builder()
                .id(report.id())
                .mode(report.mode())
                .parameter(report.parameter())
                .targetRule(report.targetRule())
                .baselineValue(report.baselineValue())
                .candidateValue(report.candidateValue())
                .canaryPercent(report.canaryPercent())
                .durationMinutes(report.durationMinutes())
                .minSamples(report.minSamples())
                .status(report.status())
                .outcome(report.outcome())
                .decisionReason(report.decisionReason())
                .canaryActive(report.canaryActive())
                .createdBy(report.createdBy())
                .notes(report.notes())
                .createdAt(report.createdAt())
                .startedAt(report.startedAt())
                .endsAt(report.endsAt())
                .endedAt(report.endedAt())
                .promotedAt(report.promotedAt())
                .planId(report.planId())
                .stopOnActiveAlert(report.stopOnActiveAlert())
                .stopWhenMinSamplesReached(report.stopWhenMinSamplesReached())
                .metrics(MetricsResponse.from(report.metrics()))
                .guardrails(GuardrailsResponse.from(report.guardrails()))
                .build();
    }

    @Data
    @Builder
    public static class MetricsResponse {
        private final VariantMetricsResponse control;
        private final VariantMetricsResponse treatment;
        private final VariantMetricsResponse observation;

        static MetricsResponse from(CalibrationExperimentMetrics metrics) {
            return MetricsResponse.builder()
                    .control(VariantMetricsResponse.from(metrics.control()))
                    .treatment(VariantMetricsResponse.from(metrics.treatment()))
                    .observation(VariantMetricsResponse.from(metrics.observation()))
                    .build();
        }
    }

    @Data
    @Builder
    public static class VariantMetricsResponse {
        private final String variant;
        private final long attempts;
        private final long successes;
        private final long failures;
        private final long rateLimited;
        private final long totalLatencyMillis;
        private final double successRate;
        private final double failureRate;
        private final double rateLimitRate;
        private final double averageLatencyMillis;

        static VariantMetricsResponse from(CalibrationExperimentMetrics.VariantMetrics metrics) {
            return VariantMetricsResponse.builder()
                    .variant(metrics.variant())
                    .attempts(metrics.attempts())
                    .successes(metrics.successes())
                    .failures(metrics.failures())
                    .rateLimited(metrics.rateLimited())
                    .totalLatencyMillis(metrics.totalLatencyMillis())
                    .successRate(metrics.successRate())
                    .failureRate(metrics.failureRate())
                    .rateLimitRate(metrics.rateLimitRate())
                    .averageLatencyMillis(metrics.averageLatencyMillis())
                    .build();
        }
    }

    @Data
    @Builder
    public static class GuardrailsResponse {
        private final int guardrailMinSamples;
        private final double maxFailureRateIncrease;
        private final double maxRateLimitRateIncrease;
        private final double maxAbsoluteFailureRate;
        private final double maxAbsoluteRateLimitRate;
        private final double maxLatencyIncreaseRatio;

        static GuardrailsResponse from(CalibrationExperimentReport.Guardrails guardrails) {
            return GuardrailsResponse.builder()
                    .guardrailMinSamples(guardrails.guardrailMinSamples())
                    .maxFailureRateIncrease(guardrails.maxFailureRateIncrease())
                    .maxRateLimitRateIncrease(guardrails.maxRateLimitRateIncrease())
                    .maxAbsoluteFailureRate(guardrails.maxAbsoluteFailureRate())
                    .maxAbsoluteRateLimitRate(guardrails.maxAbsoluteRateLimitRate())
                    .maxLatencyIncreaseRatio(guardrails.maxLatencyIncreaseRatio())
                    .build();
        }
    }
}
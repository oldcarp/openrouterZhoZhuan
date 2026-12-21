package com.openrouter.relay.calibration;

import com.openrouter.relay.exception.ApiException;
import org.springframework.stereotype.Service;

@Service
public class CalibrationExperimentReviewService {

    private final CalibrationExperimentService experimentService;

    public CalibrationExperimentReviewService(CalibrationExperimentService experimentService) {
        this.experimentService = experimentService;
    }

    public CalibrationExperimentComparison compare(String fromId, String toId) {
        if (fromId == null || fromId.isBlank() || toId == null || toId.isBlank()) {
            throw ApiException.badRequest("from 和 to 不能为空");
        }
        if (fromId.trim().equals(toId.trim())) {
            throw ApiException.badRequest("对比实验不能相同");
        }
        CalibrationExperimentReport from = experimentService.get(fromId);
        CalibrationExperimentReport to = experimentService.get(toId);
        return compare(from, to);
    }

    public CalibrationExperimentComparison compare(CalibrationExperimentReport from,
                                                   CalibrationExperimentReport to) {
        CalibrationExperimentMetrics left = from.metrics();
        CalibrationExperimentMetrics right = to.metrics();
        return new CalibrationExperimentComparison(
                from.id(), to.id(), from.mode(), to.mode(), from.parameter(), to.parameter(),
                from.status(), to.status(), from.outcome(), to.outcome(),
                from.mode().equals(to.mode()) && from.parameter().equals(to.parameter()),
                delta(left.control(), right.control()),
                delta(left.treatment(), right.treatment()),
                delta(left.observation(), right.observation()),
                effect(from),
                effect(to));
    }

    private CalibrationExperimentComparison.VariantDelta delta(
            CalibrationExperimentMetrics.VariantMetrics from,
            CalibrationExperimentMetrics.VariantMetrics to) {
        return new CalibrationExperimentComparison.VariantDelta(
                to.attempts() - from.attempts(),
                to.successes() - from.successes(),
                to.failures() - from.failures(),
                to.rateLimited() - from.rateLimited(),
                round4(to.successRate() - from.successRate()),
                round4(to.failureRate() - from.failureRate()),
                round4(to.rateLimitRate() - from.rateLimitRate()),
                round4(to.averageLatencyMillis() - from.averageLatencyMillis()));
    }

    private CalibrationExperimentComparison.EffectComparison effect(CalibrationExperimentReport report) {
        if (!CalibrationExperimentConstants.MODE_CANARY.equals(report.mode())) {
            return new CalibrationExperimentComparison.EffectComparison(
                    false, 0.0D, 0.0D, 0.0D, 0.0D);
        }
        CalibrationExperimentMetrics.VariantMetrics control = report.metrics().control();
        CalibrationExperimentMetrics.VariantMetrics treatment = report.metrics().treatment();
        boolean eligible = control.attempts() >= report.minSamples()
                && treatment.attempts() >= report.minSamples();
        double latencyRatio = control.averageLatencyMillis() <= 0.0D
                ? 0.0D : treatment.averageLatencyMillis() / control.averageLatencyMillis();
        return new CalibrationExperimentComparison.EffectComparison(
                eligible,
                round4(treatment.successRate() - control.successRate()),
                round4(treatment.failureRate() - control.failureRate()),
                round4(treatment.rateLimitRate() - control.rateLimitRate()),
                round4(latencyRatio));
    }

    private double round4(double value) {
        return Math.round(value * 10_000.0D) / 10_000.0D;
    }
}

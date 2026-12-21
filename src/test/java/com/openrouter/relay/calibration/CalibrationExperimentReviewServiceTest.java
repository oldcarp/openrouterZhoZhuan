package com.openrouter.relay.calibration;

import com.openrouter.relay.exception.ApiException;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CalibrationExperimentReviewServiceTest {

    private final CalibrationExperimentService experimentService = mock(CalibrationExperimentService.class);
    private final CalibrationExperimentReviewService service =
            new CalibrationExperimentReviewService(experimentService);

    @Test
    void comparesVariantDeltasAndCanaryEffectBetweenExperiments() {
        CalibrationExperimentReport from = report("exp-a", "CANARY",
                "scheduling.traffic_performance.weight", 5,
                variant("CONTROL", 100, 80, 20, 10, 100_000),
                variant("TREATMENT", 100, 90, 10, 5, 80_000));
        CalibrationExperimentReport to = report("exp-b", "CANARY",
                "scheduling.traffic_performance.weight", 5,
                variant("CONTROL", 120, 96, 24, 12, 110_000),
                variant("TREATMENT", 120, 108, 12, 12, 100_000));
        when(experimentService.get("exp-a")).thenReturn(from);
        when(experimentService.get("exp-b")).thenReturn(to);

        CalibrationExperimentComparison comparison = service.compare("exp-a", "exp-b");

        assertThat(comparison.comparable()).isTrue();
        assertThat(comparison.treatmentDelta().attemptsDelta()).isEqualTo(20L);
        assertThat(comparison.treatmentDelta().successRateDelta()).isEqualTo(-0.0D);
        assertThat(comparison.treatmentDelta().failureRateDelta()).isEqualTo(0.0D);
        assertThat(comparison.treatmentDelta().rateLimitRateDelta()).isEqualTo(0.05D);
        assertThat(comparison.fromEffect().treatmentMinusControlSuccessRate()).isEqualTo(0.10D);
        assertThat(comparison.fromEffect().treatmentMinusControlFailureRate()).isEqualTo(-0.10D);
        assertThat(comparison.fromEffect().treatmentToControlLatencyRatio()).isEqualTo(0.80D);
        assertThat(comparison.toEffect().treatmentMinusControlSuccessRate()).isEqualTo(0.10D);
        assertThat(comparison.fromEffect().eligibleForReview()).isTrue();
    }

    @Test
    void marksDifferentModeOrParameterAsNotDirectlyComparableAndObservationHasNoCanaryEffect() {
        CalibrationExperimentReport from = report("exp-a", "CANARY",
                "scheduling.traffic_performance.weight", 5,
                variant("CONTROL", 10, 9, 1, 0, 100), variant("TREATMENT", 10, 9, 1, 0, 100));
        CalibrationExperimentReport to = report("exp-b", "OBSERVATION",
                "relay.alert.minimum-samples", 5,
                variant("CONTROL", 0, 0, 0, 0, 0), variant("TREATMENT", 0, 0, 0, 0, 0));

        CalibrationExperimentComparison comparison = service.compare(from, to);

        assertThat(comparison.comparable()).isFalse();
        assertThat(comparison.toEffect().eligibleForReview()).isFalse();
        assertThat(comparison.toEffect().treatmentMinusControlSuccessRate()).isZero();
    }

    @Test
    void rejectsMissingOrSameExperimentIds() {
        assertThatThrownBy(() -> service.compare(null, "exp-b"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("from 和 to 不能为空");
        assertThatThrownBy(() -> service.compare("exp-a", " exp-a "))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("不能相同");
    }

    private CalibrationExperimentReport report(String id, String mode, String parameter, int minSamples,
                                               CalibrationExperimentMetrics.VariantMetrics control,
                                               CalibrationExperimentMetrics.VariantMetrics treatment) {
        LocalDateTime now = LocalDateTime.of(2026, 12, 21, 1, 0);
        return new CalibrationExperimentReport(id, mode, parameter, "traffic_performance",
                "1.0000", "1.5000", mode.equals("CANARY") ? 10 : 0, 60, minSamples,
                "COMPLETED", "candidate_eligible_for_review", "test", false, "admin", "",
                now, now, now.plusHours(1), now.plusHours(1), null,
                new CalibrationExperimentMetrics(control, treatment,
                        CalibrationExperimentMetrics.VariantMetrics.empty("OBSERVATION")),
                new CalibrationExperimentReport.Guardrails(5, 0.05D, 0.03D, 0.2D, 0.1D, 1.5D),
                null, true, false);
    }

    private CalibrationExperimentMetrics.VariantMetrics variant(String name, long attempts, long successes,
                                                                long failures, long rateLimited,
                                                                long totalLatency) {
        return CalibrationExperimentMetrics.VariantMetrics.from(
                name, attempts, successes, failures, rateLimited, totalLatency);
    }
}

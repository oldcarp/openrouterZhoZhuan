package com.openrouter.relay.calibration;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class CalibrationExperimentVisualizerTest {

    private final CalibrationExperimentVisualizer visualizer = new CalibrationExperimentVisualizer();

    @Test
    void rendersReadOnlySingleExperimentReviewWithChartsAndEscapedContent() {
        CalibrationExperimentReport report = report("exp-1", "CANARY",
                "scheduling.traffic_performance.weight", "<script>alert(1)</script>",
                variant("CONTROL", 5, 5, 0, 0, 500),
                variant("TREATMENT", 5, 3, 2, 1, 1_200));

        String html = visualizer.render(report);

        assertThat(html)
                .contains("<!doctype html>")
                .contains("校准实验复盘")
                .contains("停止条件与守卫")
                .contains("BREACHED")
                .contains("<svg")
                .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                .doesNotContain("<script>alert(1)</script>")
                .doesNotContain("javascript:");
    }

    @Test
    void rendersComparisonWithDeltasEffectsAndEscapedExperimentContent() {
        CalibrationExperimentReport from = report("exp-a", "CANARY",
                "scheduling.traffic_performance.weight", "baseline",
                variant("CONTROL", 10, 8, 2, 1, 1_000),
                variant("TREATMENT", 10, 9, 1, 0, 900));
        CalibrationExperimentReport to = report("exp-b", "CANARY",
                "scheduling.traffic_performance.weight", "<img src=x>",
                variant("CONTROL", 20, 16, 4, 2, 1_100),
                variant("TREATMENT", 20, 17, 3, 1, 1_300));
        CalibrationExperimentComparison comparison = new CalibrationExperimentComparison(
                from.id(), to.id(), from.mode(), to.mode(), from.parameter(), to.parameter(),
                from.status(), to.status(), from.outcome(), to.outcome(), true,
                new CalibrationExperimentComparison.VariantDelta(10, 8, 2, 1, 0.0D, 0.0D, 0.0D, 100.0D),
                new CalibrationExperimentComparison.VariantDelta(10, 8, 2, 1, 0.0D, 0.05D, 0.05D, 400.0D),
                new CalibrationExperimentComparison.VariantDelta(0, 0, 0, 0, 0.0D, 0.0D, 0.0D, 0.0D),
                new CalibrationExperimentComparison.EffectComparison(true, 0.10D, -0.10D, -0.10D, 0.90D),
                new CalibrationExperimentComparison.EffectComparison(true, 0.05D, -0.05D, -0.05D, 1.18D));

        String html = visualizer.renderComparison(comparison, from, to);

        assertThat(html)
                .contains("校准实验历史对比")
                .contains("同模式同参数")
                .contains("分组指标变化")
                .contains("CANARY 处置效果")
                .contains("+10")
                .contains("+5.00%")
                .contains("&lt;img src=x&gt;")
                .doesNotContain("<img src=x>")
                .contains("<svg");
    }

    private CalibrationExperimentReport report(String id, String mode, String parameter, String notes,
                                               CalibrationExperimentMetrics.VariantMetrics control,
                                               CalibrationExperimentMetrics.VariantMetrics treatment) {
        LocalDateTime now = LocalDateTime.of(2026, 12, 21, 1, 0);
        return new CalibrationExperimentReport(id, mode, parameter, "traffic_performance",
                "1.0000", "1.5000", 10, 60, 5, "ROLLED_BACK", "guardrail_breach",
                "guardrail detail", false, "admin", notes, now, now, now.plusHours(1),
                now.plusMinutes(10), null,
                new CalibrationExperimentMetrics(control, treatment,
                        CalibrationExperimentMetrics.VariantMetrics.empty("OBSERVATION")),
                new CalibrationExperimentReport.Guardrails(5, 0.05D, 0.03D, 0.2D, 0.1D, 1.5D),
                "plan-1", true, true);
    }

    private CalibrationExperimentMetrics.VariantMetrics variant(String name, long attempts, long successes,
                                                                long failures, long rateLimited,
                                                                long totalLatency) {
        return CalibrationExperimentMetrics.VariantMetrics.from(
                name, attempts, successes, failures, rateLimited, totalLatency);
    }
}

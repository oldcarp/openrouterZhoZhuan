package com.openrouter.relay.calibration;

public record CalibrationExperimentMetrics(
        VariantMetrics control,
        VariantMetrics treatment,
        VariantMetrics observation
) {
    public CalibrationExperimentMetrics {
        control = control == null ? VariantMetrics.empty(CalibrationExperimentConstants.VARIANT_CONTROL) : control;
        treatment = treatment == null ? VariantMetrics.empty(CalibrationExperimentConstants.VARIANT_TREATMENT) : treatment;
        observation = observation == null
                ? VariantMetrics.empty(CalibrationExperimentConstants.VARIANT_OBSERVATION) : observation;
    }

    public record VariantMetrics(
            String variant,
            long attempts,
            long successes,
            long failures,
            long rateLimited,
            long totalLatencyMillis,
            double successRate,
            double failureRate,
            double rateLimitRate,
            double averageLatencyMillis
    ) {
        public static VariantMetrics empty(String variant) {
            return new VariantMetrics(variant, 0L, 0L, 0L, 0L, 0L,
                    0.0D, 0.0D, 0.0D, 0.0D);
        }

        public static VariantMetrics from(String variant, long attempts, long successes, long failures,
                                          long rateLimited, long totalLatencyMillis) {
            return new VariantMetrics(variant,
                    Math.max(0L, attempts), Math.max(0L, successes), Math.max(0L, failures),
                    Math.max(0L, rateLimited), Math.max(0L, totalLatencyMillis),
                    rate(successes, attempts), rate(failures, attempts),
                    rate(rateLimited, attempts), average(totalLatencyMillis, attempts));
        }

        private static double rate(long numerator, long denominator) {
            if (denominator <= 0L) {
                return 0.0D;
            }
            return round4((double) Math.max(0L, numerator) / denominator);
        }

        private static double average(long total, long denominator) {
            if (denominator <= 0L) {
                return 0.0D;
            }
            return round4((double) Math.max(0L, total) / denominator);
        }

        private static double round4(double value) {
            return Math.round(value * 10_000.0D) / 10_000.0D;
        }
    }
}
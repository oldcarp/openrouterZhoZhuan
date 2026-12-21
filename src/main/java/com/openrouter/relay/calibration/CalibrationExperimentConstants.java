package com.openrouter.relay.calibration;

public final class CalibrationExperimentConstants {

    public static final String MODE_CANARY = "CANARY";
    public static final String MODE_OBSERVATION = "OBSERVATION";

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_ROLLED_BACK = "ROLLED_BACK";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_PROMOTED = "PROMOTED";

    public static final String VARIANT_CONTROL = "CONTROL";
    public static final String VARIANT_TREATMENT = "TREATMENT";
    public static final String VARIANT_OBSERVATION = "OBSERVATION";

    public static final String ACTIVE_SLOT = "ACTIVE";

    private CalibrationExperimentConstants() {
    }
}
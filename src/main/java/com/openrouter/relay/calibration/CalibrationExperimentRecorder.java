package com.openrouter.relay.calibration;

/**
 * 旁路记录校准实验分组的上游尝试结果，失败不得影响业务请求。
 */
@FunctionalInterface
public interface CalibrationExperimentRecorder {

    CalibrationExperimentRecorder NOOP =
            (experimentId, variant, success, latencyMillis, errorCode, upstreamStatus) -> { };

    void recordAttempt(String experimentId, String variant, boolean success, long latencyMillis,
                       String errorCode, Integer upstreamStatus);
}
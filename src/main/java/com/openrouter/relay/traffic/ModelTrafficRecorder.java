package com.openrouter.relay.traffic;

public interface ModelTrafficRecorder {

    void recordAttempt(String modelId, boolean success, long latencyMillis,
                       String errorCode, Integer upstreamStatus);

    default void recordAttempt(String modelId, boolean success, long latencyMillis,
                               String errorCode, Integer upstreamStatus,
                               String pool, String requestType) {
        recordAttempt(modelId, success, latencyMillis, errorCode, upstreamStatus);
    }

    ModelTrafficRecorder NOOP = (modelId, success, latencyMillis, errorCode, upstreamStatus) -> {
    };
}
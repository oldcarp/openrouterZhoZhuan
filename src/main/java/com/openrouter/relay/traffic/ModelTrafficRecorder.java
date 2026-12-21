package com.openrouter.relay.traffic;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

public interface ModelTrafficRecorder {

    void recordAttempt(String modelId, boolean success, long latencyMillis,
                       String errorCode, Integer upstreamStatus);

    default void recordAttempt(String modelId, boolean success, long latencyMillis,
                               String errorCode, Integer upstreamStatus,
                               String pool, String requestType) {
        recordAttempt(modelId, success, latencyMillis, errorCode, upstreamStatus);
    }

    default void recordAttemptWithUsage(String modelId, boolean success, long latencyMillis,
                                        String errorCode, Integer upstreamStatus,
                                        String pool, String requestType,
                                        long promptTokens, long completionTokens,
                                        long totalTokens, double estimatedCostUsd) {
        recordAttempt(modelId, success, latencyMillis, errorCode, upstreamStatus, pool, requestType);
    }

    /**
     * 流式请求在最终 usage 分片到达时补记 token 与成本；attempt 已在首字节前记录。
     */
    default void recordUsage(String modelId, String pool, String requestType,
                             long promptTokens, long completionTokens,
                             long totalTokens, double estimatedCostUsd) {
        recordUsage(modelId, pool, requestType,
                LocalDateTime.now().truncatedTo(ChronoUnit.HOURS),
                promptTokens, completionTokens, totalTokens, estimatedCostUsd);
    }

    default void recordUsage(String modelId, String pool, String requestType, LocalDateTime hourStart,
                             long promptTokens, long completionTokens,
                             long totalTokens, double estimatedCostUsd) {
    }

    ModelTrafficRecorder NOOP = (modelId, success, latencyMillis, errorCode, upstreamStatus) -> {
    };
}

package com.openrouter.relay.scheduler.fallback;

import java.time.LocalDateTime;

public record SwitchRecord(
        Long id,
        LocalDateTime time,
        String sessionId,
        String fromModel,
        String toModel,
        String reason,
        String status,
        String userId,
        String apiKeyId,
        Integer upstreamStatus,
        String errorType,
        String errorMessage,
        Long backoffMillis,
        Integer retryCount
) {

    public SwitchRecord(LocalDateTime time, String sessionId, String fromModel, String toModel,
                        String reason, String status) {
        this(null, time, sessionId, fromModel, toModel, reason, status,
                null, null, null, null, null, 0L, 0);
    }
}

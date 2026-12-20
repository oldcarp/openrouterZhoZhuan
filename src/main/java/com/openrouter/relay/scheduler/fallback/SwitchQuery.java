package com.openrouter.relay.scheduler.fallback;

import com.openrouter.relay.exception.ApiException;

import java.time.LocalDateTime;

public record SwitchQuery(
        String sessionId,
        String fromModel,
        String toModel,
        String reason,
        String status,
        String userId,
        String apiKeyId,
        Integer upstreamStatus,
        LocalDateTime fromTime,
        LocalDateTime toTime
) {

    public SwitchQuery {
        sessionId = trimToNull(sessionId);
        fromModel = trimToNull(fromModel);
        toModel = trimToNull(toModel);
        reason = trimToNull(reason);
        status = trimToNull(status);
        userId = trimToNull(userId);
        apiKeyId = trimToNull(apiKeyId);
        if (fromTime != null && toTime != null && fromTime.isAfter(toTime)) {
            throw ApiException.badRequest("from 不能晚于 to");
        }
    }

    public static SwitchQuery empty() {
        return new SwitchQuery(null, null, null, null, null, null, null, null, null, null);
    }

    public SwitchQuery scopedToUser(String forcedUserId) {
        String normalized = trimToNull(forcedUserId);
        if (normalized == null) {
            return this;
        }
        return new SwitchQuery(sessionId, fromModel, toModel, reason, status,
                normalized, apiKeyId, upstreamStatus, fromTime, toTime);
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
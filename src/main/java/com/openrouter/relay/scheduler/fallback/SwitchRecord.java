package com.openrouter.relay.scheduler.fallback;

import java.time.LocalDateTime;

public record SwitchRecord(
        LocalDateTime time,
        String sessionId,
        String fromModel,
        String toModel,
        String reason,
        String status
) {
}

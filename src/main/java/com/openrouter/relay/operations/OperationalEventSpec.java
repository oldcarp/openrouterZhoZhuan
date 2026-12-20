package com.openrouter.relay.operations;

import java.time.LocalDateTime;
import java.util.Map;

public record OperationalEventSpec(
        String eventType,
        String status,
        String source,
        LocalDateTime occurredAt,
        Map<String, Object> details
) {
}
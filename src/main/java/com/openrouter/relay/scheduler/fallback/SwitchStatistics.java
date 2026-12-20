package com.openrouter.relay.scheduler.fallback;

import java.time.LocalDateTime;
import java.util.Map;

public record SwitchStatistics(
        long total,
        long totalRetries,
        long totalBackoffMillis,
        double averageBackoffMillis,
        LocalDateTime firstSwitchAt,
        LocalDateTime lastSwitchAt,
        Map<String, Long> byReason,
        Map<String, Long> byStatus,
        Map<String, Long> byFromModel,
        Map<String, Long> byToModel,
        Map<String, Long> byUpstreamStatus
) {
}
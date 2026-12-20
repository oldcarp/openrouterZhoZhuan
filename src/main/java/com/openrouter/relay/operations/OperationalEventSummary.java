package com.openrouter.relay.operations;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public record OperationalEventSummary(
        int windowDays,
        long total,
        long successes,
        long degraded,
        long failed,
        Map<String, Long> byType,
        Map<String, Long> byStatus,
        List<TypeSummary> typeSummaries,
        LocalDateTime oldestOccurredAt,
        LocalDateTime newestOccurredAt
) {
    public OperationalEventSummary {
        byType = byType == null ? Map.of() : Map.copyOf(byType);
        byStatus = byStatus == null ? Map.of() : Map.copyOf(byStatus);
        typeSummaries = typeSummaries == null ? List.of() : List.copyOf(typeSummaries);
    }

    public record TypeSummary(
            String eventType,
            long total,
            long successes,
            long degraded,
            long failed
    ) {
        public double failureRate() {
            return total == 0 ? 0.0D : (double) failed / total;
        }
    }
}
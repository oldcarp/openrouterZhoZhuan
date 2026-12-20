package com.openrouter.relay.api.dto;

import com.openrouter.relay.operations.OperationalEventSummary;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Data
@Builder
public class OperationalEventSummaryResponse {
    private final int windowDays;
    private final long total;
    private final long successes;
    private final long degraded;
    private final long failed;
    private final Map<String, Long> byType;
    private final Map<String, Long> byStatus;
    private final List<TypeSummary> typeSummaries;
    private final LocalDateTime oldestOccurredAt;
    private final LocalDateTime newestOccurredAt;

    public static OperationalEventSummaryResponse from(OperationalEventSummary summary) {
        return OperationalEventSummaryResponse.builder()
                .windowDays(summary.windowDays())
                .total(summary.total())
                .successes(summary.successes())
                .degraded(summary.degraded())
                .failed(summary.failed())
                .byType(summary.byType())
                .byStatus(summary.byStatus())
                .typeSummaries(summary.typeSummaries().stream().map(TypeSummary::from).toList())
                .oldestOccurredAt(summary.oldestOccurredAt())
                .newestOccurredAt(summary.newestOccurredAt())
                .build();
    }

    @Data
    @Builder
    public static class TypeSummary {
        private final String eventType;
        private final long total;
        private final long successes;
        private final long degraded;
        private final long failed;
        private final double failureRate;

        static TypeSummary from(OperationalEventSummary.TypeSummary summary) {
            return TypeSummary.builder()
                    .eventType(summary.eventType())
                    .total(summary.total())
                    .successes(summary.successes())
                    .degraded(summary.degraded())
                    .failed(summary.failed())
                    .failureRate(summary.failureRate())
                    .build();
        }
    }
}
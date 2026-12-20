package com.openrouter.relay.api.dto;

import com.openrouter.relay.scheduler.fallback.SwitchStatistics;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

@Data
@Builder
public class SwitchStatsResponse {
    private final long total;
    private final long totalRetries;
    private final long totalBackoffMillis;
    private final double averageBackoffMillis;
    private final LocalDateTime firstSwitchAt;
    private final LocalDateTime lastSwitchAt;
    private final Map<String, Long> byReason;
    private final Map<String, Long> byStatus;
    private final Map<String, Long> byFromModel;
    private final Map<String, Long> byToModel;
    private final Map<String, Long> byUpstreamStatus;

    public static SwitchStatsResponse from(SwitchStatistics statistics) {
        return SwitchStatsResponse.builder()
                .total(statistics.total())
                .totalRetries(statistics.totalRetries())
                .totalBackoffMillis(statistics.totalBackoffMillis())
                .averageBackoffMillis(statistics.averageBackoffMillis())
                .firstSwitchAt(statistics.firstSwitchAt())
                .lastSwitchAt(statistics.lastSwitchAt())
                .byReason(statistics.byReason())
                .byStatus(statistics.byStatus())
                .byFromModel(statistics.byFromModel())
                .byToModel(statistics.byToModel())
                .byUpstreamStatus(statistics.byUpstreamStatus())
                .build();
    }
}
package com.openrouter.relay.api.dto;

import com.openrouter.relay.governance.GovernanceArchiveObjectStats;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

@Data
@Builder
public class GovernanceArchiveObjectStatsResponse {
    private final LocalDateTime generatedAt;
    private final long totalObjects;
    private final long totalSizeBytes;
    private final Map<String, Long> byTarget;
    private final Map<String, Long> byVerificationStatus;
    private final Map<String, Long> byRestoreStatus;
    private final Map<String, Long> byLifecycleState;
    private final long failedVerificationObjects;
    private final long dueLifecycleObjects;

    public static GovernanceArchiveObjectStatsResponse from(GovernanceArchiveObjectStats stats) {
        return GovernanceArchiveObjectStatsResponse.builder()
                .generatedAt(stats.generatedAt())
                .totalObjects(stats.totalObjects())
                .totalSizeBytes(stats.totalSizeBytes())
                .byTarget(stats.byTarget())
                .byVerificationStatus(stats.byVerificationStatus())
                .byRestoreStatus(stats.byRestoreStatus())
                .byLifecycleState(stats.byLifecycleState())
                .failedVerificationObjects(stats.failedVerificationObjects())
                .dueLifecycleObjects(stats.dueLifecycleObjects())
                .build();
    }
}

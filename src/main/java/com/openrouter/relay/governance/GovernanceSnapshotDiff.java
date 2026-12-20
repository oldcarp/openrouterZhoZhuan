package com.openrouter.relay.governance;

import java.time.LocalDateTime;
import java.util.List;

public record GovernanceSnapshotDiff(
        String fromSnapshotId,
        String toSnapshotId,
        LocalDateTime fromGeneratedAt,
        LocalDateTime toGeneratedAt,
        int fromWindowDays,
        int toWindowDays,
        long datasetCountDelta,
        long totalRowsDelta,
        long eligibleRowsDelta,
        long trafficAttemptsDelta,
        long trafficTokensDelta,
        long hourlyAttemptsDelta,
        List<DatasetDelta> datasets
) {
    public GovernanceSnapshotDiff {
        datasets = datasets == null ? List.of() : List.copyOf(datasets);
    }

    public record DatasetDelta(
            String dataset,
            long fromTotalRows,
            long toTotalRows,
            long totalRowsDelta,
            long fromEligibleRows,
            long toEligibleRows,
            long eligibleRowsDelta,
            int fromRetentionDays,
            int toRetentionDays,
            String fromStatus,
            String toStatus
    ) {
    }
}
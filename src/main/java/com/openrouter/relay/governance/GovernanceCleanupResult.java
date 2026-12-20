package com.openrouter.relay.governance;

import java.time.LocalDateTime;
import java.util.List;

public record GovernanceCleanupResult(
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        boolean dryRun,
        List<DatasetCleanup> datasets
) {
    public GovernanceCleanupResult {
        datasets = datasets == null ? List.of() : List.copyOf(datasets);
    }

    public record DatasetCleanup(
            String dataset,
            String tableName,
            int retentionDays,
            String cutoff,
            long eligibleRows,
            long deletedRows,
            int batches,
            boolean truncated,
            String status
    ) {
    }
}
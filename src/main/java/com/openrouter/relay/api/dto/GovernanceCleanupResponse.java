package com.openrouter.relay.api.dto;

import com.openrouter.relay.governance.GovernanceCleanupResult;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
public class GovernanceCleanupResponse {

    private final LocalDateTime startedAt;
    private final LocalDateTime finishedAt;
    private final boolean dryRun;
    private final List<DatasetResult> datasets;

    public static GovernanceCleanupResponse from(GovernanceCleanupResult result) {
        return GovernanceCleanupResponse.builder()
                .startedAt(result.startedAt())
                .finishedAt(result.finishedAt())
                .dryRun(result.dryRun())
                .datasets(result.datasets().stream().map(DatasetResult::from).toList())
                .build();
    }

    @Data
    @Builder
    public static class DatasetResult {
        private final String dataset;
        private final String tableName;
        private final int retentionDays;
        private final String cutoff;
        private final long eligibleRows;
        private final long deletedRows;
        private final int batches;
        private final boolean truncated;
        private final String status;

        static DatasetResult from(GovernanceCleanupResult.DatasetCleanup cleanup) {
            return DatasetResult.builder()
                    .dataset(cleanup.dataset())
                    .tableName(cleanup.tableName())
                    .retentionDays(cleanup.retentionDays())
                    .cutoff(cleanup.cutoff())
                    .eligibleRows(cleanup.eligibleRows())
                    .deletedRows(cleanup.deletedRows())
                    .batches(cleanup.batches())
                    .truncated(cleanup.truncated())
                    .status(cleanup.status())
                    .build();
        }
    }
}
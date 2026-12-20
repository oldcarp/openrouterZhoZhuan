package com.openrouter.relay.governance;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public record GovernanceReport(
        LocalDateTime generatedAt,
        List<DatasetSnapshot> datasets,
        Map<String, Long> auditByAction,
        Map<String, Long> switchesByReason,
        Map<String, Long> switchesByStatus,
        List<TrafficModelSummary> trafficByModel,
        long quotaRows,
        long quotaTokens,
        long quotaRequests,
        long archivedSessions,
        long archivedMessages,
        String archivedOldestAt,
        String archivedNewestAt,
        Map<String, Long> archivedByModel
) {
    public GovernanceReport {
        datasets = datasets == null ? List.of() : List.copyOf(datasets);
        auditByAction = auditByAction == null ? Map.of() : Map.copyOf(auditByAction);
        switchesByReason = switchesByReason == null ? Map.of() : Map.copyOf(switchesByReason);
        switchesByStatus = switchesByStatus == null ? Map.of() : Map.copyOf(switchesByStatus);
        trafficByModel = trafficByModel == null ? List.of() : List.copyOf(trafficByModel);
        archivedByModel = archivedByModel == null ? Map.of() : Map.copyOf(archivedByModel);
    }

    public record DatasetSnapshot(
            String dataset,
            String tableName,
            int retentionDays,
            long totalRows,
            long eligibleRows,
            String cutoff,
            String oldestValue,
            String newestValue,
            String status
    ) {
    }

    public record TrafficModelSummary(
            String modelId,
            long attempts,
            long successes,
            long failures,
            long rateLimited,
            long totalLatencyMillis,
            double averageLatencyMillis
    ) {
    }
}
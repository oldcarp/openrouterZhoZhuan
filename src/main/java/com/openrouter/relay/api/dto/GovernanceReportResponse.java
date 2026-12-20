package com.openrouter.relay.api.dto;

import com.openrouter.relay.governance.GovernanceReport;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Data
@Builder
public class GovernanceReportResponse {

    private final LocalDateTime generatedAt;
    private final List<Dataset> datasets;
    private final Map<String, Long> auditByAction;
    private final Map<String, Long> switchesByReason;
    private final Map<String, Long> switchesByStatus;
    private final List<TrafficModel> trafficByModel;
    private final long quotaRows;
    private final long quotaTokens;
    private final long quotaRequests;
    private final long archivedSessions;
    private final long archivedMessages;
    private final String archivedOldestAt;
    private final String archivedNewestAt;
    private final Map<String, Long> archivedByModel;

    public static GovernanceReportResponse from(GovernanceReport report) {
        return GovernanceReportResponse.builder()
                .generatedAt(report.generatedAt())
                .datasets(report.datasets().stream().map(Dataset::from).toList())
                .auditByAction(report.auditByAction())
                .switchesByReason(report.switchesByReason())
                .switchesByStatus(report.switchesByStatus())
                .trafficByModel(report.trafficByModel().stream().map(TrafficModel::from).toList())
                .quotaRows(report.quotaRows())
                .quotaTokens(report.quotaTokens())
                .quotaRequests(report.quotaRequests())
                .archivedSessions(report.archivedSessions())
                .archivedMessages(report.archivedMessages())
                .archivedOldestAt(report.archivedOldestAt())
                .archivedNewestAt(report.archivedNewestAt())
                .archivedByModel(report.archivedByModel())
                .build();
    }

    @Data
    @Builder
    public static class Dataset {
        private final String dataset;
        private final String tableName;
        private final int retentionDays;
        private final long totalRows;
        private final long eligibleRows;
        private final String cutoff;
        private final String oldestValue;
        private final String newestValue;
        private final String status;

        static Dataset from(GovernanceReport.DatasetSnapshot snapshot) {
            return Dataset.builder()
                    .dataset(snapshot.dataset())
                    .tableName(snapshot.tableName())
                    .retentionDays(snapshot.retentionDays())
                    .totalRows(snapshot.totalRows())
                    .eligibleRows(snapshot.eligibleRows())
                    .cutoff(snapshot.cutoff())
                    .oldestValue(snapshot.oldestValue())
                    .newestValue(snapshot.newestValue())
                    .status(snapshot.status())
                    .build();
        }
    }

    @Data
    @Builder
    public static class TrafficModel {
        private final String modelId;
        private final long attempts;
        private final long successes;
        private final long failures;
        private final long rateLimited;
        private final long totalLatencyMillis;
        private final double averageLatencyMillis;

        static TrafficModel from(GovernanceReport.TrafficModelSummary summary) {
            return TrafficModel.builder()
                    .modelId(summary.modelId())
                    .attempts(summary.attempts())
                    .successes(summary.successes())
                    .failures(summary.failures())
                    .rateLimited(summary.rateLimited())
                    .totalLatencyMillis(summary.totalLatencyMillis())
                    .averageLatencyMillis(summary.averageLatencyMillis())
                    .build();
        }
    }
}
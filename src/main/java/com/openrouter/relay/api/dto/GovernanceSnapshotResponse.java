package com.openrouter.relay.api.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.openrouter.relay.governance.GovernanceReportSnapshotEntity;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class GovernanceSnapshotResponse {
    private final String id;
    private final LocalDateTime generatedAt;
    private final String triggerType;
    private final int windowDays;
    private final int horizonDays;
    private final int hourlyDays;
    private final int hourlyHorizonHours;
    private final long datasetCount;
    private final long totalRows;
    private final long eligibleRows;
    private final String archiveStatus;
    private final String archiveTarget;
    private final String archiveLocation;
    private final String archiveError;
    private final String payloadHash;
    private final long payloadSizeBytes;
    private final LocalDateTime createdAt;
    private final JsonNode payload;

    public static GovernanceSnapshotResponse summary(GovernanceReportSnapshotEntity snapshot) {
        return base(snapshot).build();
    }

    public static GovernanceSnapshotResponse detail(GovernanceReportSnapshotEntity snapshot, JsonNode payload) {
        return base(snapshot).payload(payload).build();
    }

    private static GovernanceSnapshotResponseBuilder base(GovernanceReportSnapshotEntity snapshot) {
        return GovernanceSnapshotResponse.builder()
                .id(snapshot.getId())
                .generatedAt(snapshot.getGeneratedAt())
                .triggerType(snapshot.getTriggerType())
                .windowDays(snapshot.getWindowDays())
                .horizonDays(snapshot.getHorizonDays())
                .hourlyDays(snapshot.getHourlyDays())
                .hourlyHorizonHours(snapshot.getHourlyHorizonHours())
                .datasetCount(snapshot.getDatasetCount())
                .totalRows(snapshot.getTotalRows())
                .eligibleRows(snapshot.getEligibleRows())
                .archiveStatus(snapshot.getArchiveStatus())
                .archiveTarget(snapshot.getArchiveTarget())
                .archiveLocation(snapshot.getArchiveLocation())
                .archiveError(snapshot.getArchiveError())
                .payloadHash(snapshot.getPayloadHash())
                .payloadSizeBytes(snapshot.getPayloadSizeBytes())
                .createdAt(snapshot.getCreatedAt());
    }
}
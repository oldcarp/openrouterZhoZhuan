package com.openrouter.relay.governance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "governance_report_snapshots", indexes = {
        @Index(name = "idx_governance_snapshots_generated", columnList = "generated_at"),
        @Index(name = "idx_governance_snapshots_archive", columnList = "archive_status")
})
public class GovernanceReportSnapshotEntity {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "generated_at", nullable = false)
    private LocalDateTime generatedAt;

    @Column(name = "trigger_type", nullable = false, length = 16)
    private String triggerType;

    @Column(name = "window_days", nullable = false)
    private int windowDays;

    @Column(name = "horizon_days", nullable = false)
    private int horizonDays;

    @Column(name = "hourly_days", nullable = false)
    private int hourlyDays;

    @Column(name = "hourly_horizon_hours", nullable = false)
    private int hourlyHorizonHours;

    @Column(name = "dataset_count", nullable = false)
    private long datasetCount;

    @Column(name = "total_rows", nullable = false)
    private long totalRows;

    @Column(name = "eligible_rows", nullable = false)
    private long eligibleRows;

    @Column(name = "archive_status", nullable = false, length = 32)
    private String archiveStatus;

    @Column(name = "archive_target", length = 16)
    private String archiveTarget;

    @Column(name = "archive_location", length = 512)
    private String archiveLocation;

    @Column(name = "archive_error", length = 512)
    private String archiveError;

    @Column(name = "payload_hash", nullable = false, length = 64)
    private String payloadHash;

    @Column(name = "payload_size_bytes", nullable = false)
    private long payloadSizeBytes;

    @Lob
    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    private String payloadJson;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
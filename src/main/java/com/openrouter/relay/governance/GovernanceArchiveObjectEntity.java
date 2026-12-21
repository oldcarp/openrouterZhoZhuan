package com.openrouter.relay.governance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "governance_archive_objects", indexes = {
        @Index(name = "idx_archive_objects_snapshot", columnList = "snapshot_id"),
        @Index(name = "idx_archive_objects_target", columnList = "target"),
        @Index(name = "idx_archive_objects_verification", columnList = "verification_status"),
        @Index(name = "idx_archive_objects_lifecycle", columnList = "lifecycle_expires_at")
})
public class GovernanceArchiveObjectEntity {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "snapshot_id", nullable = false, length = 64)
    private String snapshotId;

    @Column(nullable = false, length = 16)
    private String target;

    @Column(nullable = false, length = 512)
    private String location;

    @Column(name = "object_key", nullable = false, length = 512)
    private String objectKey;

    @Column(length = 128)
    private String bucket;

    @Column(name = "checksum_sha256", nullable = false, length = 64)
    private String checksumSha256;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "verification_status", nullable = false, length = 32)
    private String verificationStatus;

    @Column(name = "verification_method", length = 32)
    private String verificationMethod;

    @Column(name = "last_verified_at")
    private LocalDateTime lastVerifiedAt;

    @Column(name = "last_verification_error", length = 512)
    private String lastVerificationError;

    @Column(name = "verification_count", nullable = false)
    private int verificationCount;

    @Column(name = "restore_status", nullable = false, length = 32)
    private String restoreStatus;

    @Column(name = "last_restore_verified_at")
    private LocalDateTime lastRestoreVerifiedAt;

    @Column(name = "restore_verification_count", nullable = false)
    private int restoreVerificationCount;

    @Column(name = "lifecycle_policy", nullable = false, length = 128)
    private String lifecyclePolicy;

    @Column(name = "lifecycle_retention_days", nullable = false)
    private int lifecycleRetentionDays;

    @Column(name = "lifecycle_expires_at")
    private LocalDateTime lifecycleExpiresAt;

    @Column(name = "archived_at", nullable = false)
    private LocalDateTime archivedAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}

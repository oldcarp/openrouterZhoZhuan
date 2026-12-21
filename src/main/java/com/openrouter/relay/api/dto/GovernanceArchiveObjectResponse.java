package com.openrouter.relay.api.dto;

import com.openrouter.relay.governance.GovernanceArchiveObjectEntity;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class GovernanceArchiveObjectResponse {
    private final String id;
    private final String snapshotId;
    private final String target;
    private final String location;
    private final String objectKey;
    private final String bucket;
    private final String checksumSha256;
    private final long sizeBytes;
    private final String verificationStatus;
    private final String verificationMethod;
    private final LocalDateTime lastVerifiedAt;
    private final String lastVerificationError;
    private final int verificationCount;
    private final String restoreStatus;
    private final LocalDateTime lastRestoreVerifiedAt;
    private final int restoreVerificationCount;
    private final String lifecyclePolicy;
    private final int lifecycleRetentionDays;
    private final LocalDateTime lifecycleExpiresAt;
    private final String lifecycleState;
    private final boolean lifecycleDue;
    private final LocalDateTime archivedAt;
    private final LocalDateTime createdAt;
    private final LocalDateTime updatedAt;

    public static GovernanceArchiveObjectResponse from(GovernanceArchiveObjectEntity entity,
                                                        String lifecycleState) {
        return GovernanceArchiveObjectResponse.builder()
                .id(entity.getId())
                .snapshotId(entity.getSnapshotId())
                .target(entity.getTarget())
                .location(entity.getLocation())
                .objectKey(entity.getObjectKey())
                .bucket(entity.getBucket())
                .checksumSha256(entity.getChecksumSha256())
                .sizeBytes(entity.getSizeBytes())
                .verificationStatus(entity.getVerificationStatus())
                .verificationMethod(entity.getVerificationMethod())
                .lastVerifiedAt(entity.getLastVerifiedAt())
                .lastVerificationError(entity.getLastVerificationError())
                .verificationCount(entity.getVerificationCount())
                .restoreStatus(entity.getRestoreStatus())
                .lastRestoreVerifiedAt(entity.getLastRestoreVerifiedAt())
                .restoreVerificationCount(entity.getRestoreVerificationCount())
                .lifecyclePolicy(entity.getLifecyclePolicy())
                .lifecycleRetentionDays(entity.getLifecycleRetentionDays())
                .lifecycleExpiresAt(entity.getLifecycleExpiresAt())
                .lifecycleState(lifecycleState)
                .lifecycleDue("EXPIRED".equalsIgnoreCase(lifecycleState))
                .archivedAt(entity.getArchivedAt())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }
}

package com.openrouter.relay.api.dto;

import com.openrouter.relay.governance.GovernanceArchiveVerificationResult;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class GovernanceArchiveVerificationResponse {
    private final String objectId;
    private final String snapshotId;
    private final String target;
    private final String status;
    private final String previousStatus;
    private final String expectedChecksumSha256;
    private final String actualChecksumSha256;
    private final long expectedSizeBytes;
    private final long actualSizeBytes;
    private final boolean checksumMatches;
    private final boolean sizeMatches;
    private final boolean restoreRequested;
    private final boolean restoreVerified;
    private final String restoreStatus;
    private final String error;
    private final LocalDateTime verifiedAt;

    public static GovernanceArchiveVerificationResponse from(GovernanceArchiveVerificationResult result) {
        return GovernanceArchiveVerificationResponse.builder()
                .objectId(result.objectId())
                .snapshotId(result.snapshotId())
                .target(result.target())
                .status(result.status())
                .previousStatus(result.previousStatus())
                .expectedChecksumSha256(result.expectedChecksumSha256())
                .actualChecksumSha256(result.actualChecksumSha256())
                .expectedSizeBytes(result.expectedSizeBytes())
                .actualSizeBytes(result.actualSizeBytes())
                .checksumMatches(result.checksumMatches())
                .sizeMatches(result.sizeMatches())
                .restoreRequested(result.restoreRequested())
                .restoreVerified(result.restoreVerified())
                .restoreStatus(result.restoreStatus())
                .error(result.error())
                .verifiedAt(result.verifiedAt())
                .build();
    }
}

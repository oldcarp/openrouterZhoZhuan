package com.openrouter.relay.governance;

import java.time.LocalDateTime;

public record GovernanceArchiveVerificationResult(
        String objectId,
        String snapshotId,
        String target,
        String status,
        String previousStatus,
        String expectedChecksumSha256,
        String actualChecksumSha256,
        long expectedSizeBytes,
        long actualSizeBytes,
        boolean checksumMatches,
        boolean sizeMatches,
        boolean restoreRequested,
        boolean restoreVerified,
        String restoreStatus,
        String error,
        LocalDateTime verifiedAt
) {
    public boolean healthy() {
        return "VERIFIED".equals(status);
    }

    public boolean restorationHealthy() {
        return !restoreRequested || restoreVerified;
    }
}

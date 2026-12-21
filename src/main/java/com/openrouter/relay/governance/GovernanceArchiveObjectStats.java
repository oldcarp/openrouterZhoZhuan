package com.openrouter.relay.governance;

import java.time.LocalDateTime;
import java.util.Map;

public record GovernanceArchiveObjectStats(
        LocalDateTime generatedAt,
        long totalObjects,
        long totalSizeBytes,
        Map<String, Long> byTarget,
        Map<String, Long> byVerificationStatus,
        Map<String, Long> byRestoreStatus,
        Map<String, Long> byLifecycleState,
        long failedVerificationObjects,
        long dueLifecycleObjects
) {
}

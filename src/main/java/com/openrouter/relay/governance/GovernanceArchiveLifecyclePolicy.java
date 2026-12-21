package com.openrouter.relay.governance;

import java.time.LocalDateTime;
import java.util.Map;

public record GovernanceArchiveLifecyclePolicy(
        LocalDateTime generatedAt,
        String archiveMode,
        int retentionDays,
        String s3RuleId,
        String s3Bucket,
        String s3Prefix,
        String localDirectory,
        boolean s3LifecycleEnabled,
        long dueObjects,
        long activeObjects,
        long foreverObjects,
        Map<String, Object> s3LifecycleRule
) {
}

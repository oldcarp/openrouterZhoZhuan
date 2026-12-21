package com.openrouter.relay.api.dto;

import com.openrouter.relay.governance.GovernanceArchiveLifecyclePolicy;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

@Data
@Builder
public class GovernanceArchiveLifecyclePolicyResponse {
    private final LocalDateTime generatedAt;
    private final String archiveMode;
    private final int retentionDays;
    private final String s3RuleId;
    private final String s3Bucket;
    private final String s3Prefix;
    private final String localDirectory;
    private final boolean s3LifecycleEnabled;
    private final long dueObjects;
    private final long activeObjects;
    private final long foreverObjects;
    private final Map<String, Object> s3LifecycleRule;

    public static GovernanceArchiveLifecyclePolicyResponse from(GovernanceArchiveLifecyclePolicy policy) {
        return GovernanceArchiveLifecyclePolicyResponse.builder()
                .generatedAt(policy.generatedAt())
                .archiveMode(policy.archiveMode())
                .retentionDays(policy.retentionDays())
                .s3RuleId(policy.s3RuleId())
                .s3Bucket(policy.s3Bucket())
                .s3Prefix(policy.s3Prefix())
                .localDirectory(policy.localDirectory())
                .s3LifecycleEnabled(policy.s3LifecycleEnabled())
                .dueObjects(policy.dueObjects())
                .activeObjects(policy.activeObjects())
                .foreverObjects(policy.foreverObjects())
                .s3LifecycleRule(policy.s3LifecycleRule())
                .build();
    }
}

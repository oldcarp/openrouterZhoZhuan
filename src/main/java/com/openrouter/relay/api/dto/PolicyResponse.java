package com.openrouter.relay.api.dto;

import com.openrouter.relay.policy.PolicyScope;
import com.openrouter.relay.policy.RelayPolicyEntity;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class PolicyResponse {
    private final String id;
    private final PolicyScope scopeType;
    private final String scopeId;
    private final Integer dailyTokenLimit;
    private final Integer requestWindowLimit;
    private final Integer schedulingPriorityLimit;
    private final Double schedulingWeight;
    private final boolean enabled;
    private final LocalDateTime createdAt;
    private final LocalDateTime updatedAt;

    public static PolicyResponse from(RelayPolicyEntity entity) {
        return PolicyResponse.builder()
                .id(entity.getId())
                .scopeType(entity.getScopeType())
                .scopeId(entity.getScopeId())
                .dailyTokenLimit(entity.getDailyTokenLimit())
                .requestWindowLimit(entity.getRequestWindowLimit())
                .schedulingPriorityLimit(entity.getSchedulingPriorityLimit())
                .schedulingWeight(entity.getSchedulingWeight())
                .enabled(entity.isEnabled())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }
}
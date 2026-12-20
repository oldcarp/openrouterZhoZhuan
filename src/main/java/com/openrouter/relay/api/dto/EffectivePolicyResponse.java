package com.openrouter.relay.api.dto;

import com.openrouter.relay.policy.EffectivePolicy;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class EffectivePolicyResponse {
    private final String apiKeyId;
    private final int dailyTokenLimit;
    private final int requestWindowLimit;
    private final int schedulingPriorityLimit;
    private final double schedulingWeight;

    public static EffectivePolicyResponse from(String apiKeyId, EffectivePolicy policy) {
        return EffectivePolicyResponse.builder()
                .apiKeyId(apiKeyId)
                .dailyTokenLimit(policy.dailyTokenLimit())
                .requestWindowLimit(policy.requestWindowLimit())
                .schedulingPriorityLimit(policy.schedulingPriorityLimit())
                .schedulingWeight(policy.schedulingWeight())
                .build();
    }
}
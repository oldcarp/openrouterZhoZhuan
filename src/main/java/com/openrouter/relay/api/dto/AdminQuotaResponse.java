package com.openrouter.relay.api.dto;

import com.openrouter.relay.quota.QuotaAdministrationService;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class AdminQuotaResponse {
    private final String apiKeyId;
    private final int dailyTokenLimit;
    private final int requestWindowLimit;
    private final int schedulingPriorityLimit;
    private final double schedulingWeight;
    private final int totalUsedTokens;
    private final int totalRequests;
    private final List<QuotaUsageItemResponse> items;

    public static AdminQuotaResponse from(QuotaAdministrationService.QuotaSnapshot snapshot) {
        return AdminQuotaResponse.builder()
                .apiKeyId(snapshot.apiKeyId())
                .dailyTokenLimit(snapshot.effectivePolicy().dailyTokenLimit())
                .requestWindowLimit(snapshot.effectivePolicy().requestWindowLimit())
                .schedulingPriorityLimit(snapshot.effectivePolicy().schedulingPriorityLimit())
                .schedulingWeight(snapshot.effectivePolicy().schedulingWeight())
                .totalUsedTokens(snapshot.totalUsedTokens())
                .totalRequests(snapshot.totalRequests())
                .items(snapshot.items().stream().map(QuotaUsageItemResponse::from).toList())
                .build();
    }
}
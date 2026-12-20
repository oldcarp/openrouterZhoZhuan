package com.openrouter.relay.api.dto;

import com.openrouter.relay.quota.ledger.QuotaUsageEntity;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class QuotaUsageItemResponse {
    private final String modelId;
    private final int usedTokens;
    private final int tokenLimit;
    private final int requestWindowUsed;
    private final int requestWindowLimit;

    public static QuotaUsageItemResponse from(QuotaUsageEntity entity) {
        return QuotaUsageItemResponse.builder()
                .modelId(entity.getModelId())
                .usedTokens(entity.getUsedTokens())
                .tokenLimit(entity.getTokenLimit())
                .requestWindowUsed(entity.getRequestWindowUsed())
                .requestWindowLimit(entity.getRequestWindowLimit())
                .build();
    }
}
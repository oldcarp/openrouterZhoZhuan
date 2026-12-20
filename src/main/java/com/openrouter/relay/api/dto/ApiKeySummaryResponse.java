package com.openrouter.relay.api.dto;

import com.openrouter.relay.model.ApiKeyEntity;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class ApiKeySummaryResponse {
    private final String id;
    private final String userId;
    private final String prefix;
    private final String name;
    private final boolean enabled;
    private final boolean expired;
    private final Integer rateLimitRpm;
    private final LocalDateTime createdAt;
    private final LocalDateTime expiresAt;
    private final LocalDateTime lastUsedAt;

    public static ApiKeySummaryResponse from(ApiKeyEntity entity) {
        return ApiKeySummaryResponse.builder()
                .id(entity.getId())
                .userId(entity.getUserId())
                .prefix(entity.getPrefix())
                .name(entity.getName())
                .enabled(entity.isEnabled())
                .expired(entity.getExpiresAt() != null && !entity.getExpiresAt().isAfter(LocalDateTime.now()))
                .rateLimitRpm(entity.getRateLimitRpm() == null ? 0 : entity.getRateLimitRpm())
                .createdAt(entity.getCreatedAt())
                .expiresAt(entity.getExpiresAt())
                .lastUsedAt(entity.getLastUsedAt())
                .build();
    }
}
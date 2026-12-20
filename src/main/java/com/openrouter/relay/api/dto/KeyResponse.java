package com.openrouter.relay.api.dto;

import com.openrouter.relay.model.ApiKeyEntity;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class KeyResponse {
    private final String id;
    private final String token;
    private final String userId;
    private final String prefix;
    private final String name;
    private final boolean enabled;
    private final boolean expired;
    private final Integer monthlyQuota;
    private final Integer usedQuota;
    private final Integer rateLimitRpm;
    private final LocalDateTime createdAt;
    private final LocalDateTime expiresAt;
    private final LocalDateTime lastUsedAt;

    public static KeyResponse from(ApiKeyEntity entity, String token) {
        return KeyResponse.builder()
                .id(entity.getId())
                .token(token)
                .userId(entity.getUserId())
                .prefix(entity.getPrefix())
                .name(entity.getName())
                .enabled(entity.isEnabled())
                .expired(entity.getExpiresAt() != null && !entity.getExpiresAt().isAfter(LocalDateTime.now()))
                .monthlyQuota(entity.getMonthlyQuota())
                .usedQuota(entity.getUsedQuota())
                .rateLimitRpm(entity.getRateLimitRpm() == null ? 0 : entity.getRateLimitRpm())
                .createdAt(entity.getCreatedAt())
                .expiresAt(entity.getExpiresAt())
                .lastUsedAt(entity.getLastUsedAt())
                .build();
    }
}
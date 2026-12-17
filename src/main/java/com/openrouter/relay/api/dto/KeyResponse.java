package com.openrouter.relay.api.dto;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class KeyResponse {
    private final String id;
    private final String prefix;
    private final String name;
    private final boolean enabled;
    private final Integer monthlyQuota;
    private final Integer usedQuota;
    private final LocalDateTime expiresAt;
    private final LocalDateTime lastUsedAt;
}

package com.openrouter.relay.api.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class AuthResponse {
    private final String userId;
    private final String username;
    private final String apiKeyId;
    private final String apiKey;
}
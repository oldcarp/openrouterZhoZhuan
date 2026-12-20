package com.openrouter.relay.auth;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class AuthResult {
    private final String userId;
    private final String username;
    private final String apiKeyId;
    private final String token;
}
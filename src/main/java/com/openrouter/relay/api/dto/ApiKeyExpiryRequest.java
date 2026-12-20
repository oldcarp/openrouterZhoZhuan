package com.openrouter.relay.api.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ApiKeyExpiryRequest {
    private LocalDateTime expiresAt;
}
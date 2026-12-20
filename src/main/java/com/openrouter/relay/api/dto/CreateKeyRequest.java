package com.openrouter.relay.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class CreateKeyRequest {
    @NotBlank
    @Size(max = 128)
    private String name;

    private LocalDateTime expiresAt;

    @Min(0)
    @Max(100000)
    private Integer rateLimitRpm;
}
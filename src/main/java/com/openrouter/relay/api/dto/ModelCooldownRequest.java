package com.openrouter.relay.api.dto;

import jakarta.validation.constraints.Min;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ModelCooldownRequest {
    @Min(1)
    private Long durationSeconds;
    private LocalDateTime until;
}
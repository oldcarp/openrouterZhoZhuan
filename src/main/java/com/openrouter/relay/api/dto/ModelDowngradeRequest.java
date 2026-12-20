package com.openrouter.relay.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

@Data
public class ModelDowngradeRequest {
    @Min(0)
    @Max(99)
    private Integer priority;

    @Min(1)
    @Max(99)
    private Integer delta;
}
package com.openrouter.relay.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class ModelPriorityRequest {
    @NotNull
    @Min(0)
    @Max(99)
    private Integer priority;
}
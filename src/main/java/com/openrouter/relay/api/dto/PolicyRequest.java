package com.openrouter.relay.api.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

@Data
public class PolicyRequest {
    @Min(0)
    private Integer dailyTokenLimit;

    @Min(0)
    private Integer requestWindowLimit;

    @Min(0)
    @Max(99)
    private Integer schedulingPriorityLimit;

    @DecimalMin("0.1")
    @DecimalMax("100.0")
    private Double schedulingWeight;

    private Boolean enabled;
}
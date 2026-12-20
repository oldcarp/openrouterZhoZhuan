package com.openrouter.relay.api.dto;

import jakarta.validation.constraints.Min;
import lombok.Data;

@Data
public class QuotaAdjustmentRequest {
    @Min(0)
    private Integer dailyTokenLimit;

    @Min(0)
    private Integer requestWindowLimit;

    private Boolean resetToday;
}
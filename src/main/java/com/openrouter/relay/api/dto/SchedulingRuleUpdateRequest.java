package com.openrouter.relay.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class SchedulingRuleUpdateRequest {

    private Double baseWeight;
    private Double canaryWeight;
    private Integer canaryPercent;
    private Boolean enabled;
    private String description;
}
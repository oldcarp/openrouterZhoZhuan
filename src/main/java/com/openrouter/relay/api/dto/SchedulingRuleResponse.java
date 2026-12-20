package com.openrouter.relay.api.dto;

import com.openrouter.relay.scheduler.rule.SchedulingRuleConfiguration;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class SchedulingRuleResponse {

    private final String name;
    private final double defaultWeight;
    private final double baseWeight;
    private final Double canaryWeight;
    private final int canaryPercent;
    private final boolean enabled;
    private final boolean overridden;
    private final String description;
    private final LocalDateTime createdAt;
    private final LocalDateTime updatedAt;

    public static SchedulingRuleResponse from(SchedulingRuleConfiguration configuration) {
        return SchedulingRuleResponse.builder()
                .name(configuration.name())
                .defaultWeight(configuration.defaultWeight())
                .baseWeight(configuration.baseWeight())
                .canaryWeight(configuration.canaryWeight())
                .canaryPercent(configuration.canaryPercent())
                .enabled(configuration.enabled())
                .overridden(configuration.overridden())
                .description(configuration.description())
                .createdAt(configuration.createdAt())
                .updatedAt(configuration.updatedAt())
                .build();
    }
}
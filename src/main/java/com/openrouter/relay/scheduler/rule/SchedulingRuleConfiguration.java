package com.openrouter.relay.scheduler.rule;

import java.time.LocalDateTime;

public record SchedulingRuleConfiguration(
        String name,
        double defaultWeight,
        double baseWeight,
        Double canaryWeight,
        int canaryPercent,
        boolean enabled,
        boolean overridden,
        String description,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}
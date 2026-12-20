package com.openrouter.relay.scheduler.rule;

public record SchedulingRuleSpec(
        Double baseWeight,
        Double canaryWeight,
        Integer canaryPercent,
        Boolean enabled,
        String description
) {
}
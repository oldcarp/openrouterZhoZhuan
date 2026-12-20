package com.openrouter.relay.policy;

public record PolicySpec(
        Integer dailyTokenLimit,
        Integer requestWindowLimit,
        Integer schedulingPriorityLimit,
        Double schedulingWeight,
        Boolean enabled
) {
}
package com.openrouter.relay.scheduler.strategy;

/**
 * 某条评分规则在当前调度上下文中的运行时配置解析结果。
 */
public record ResolvedScoringRule(
        boolean enabled,
        double baseWeight,
        double canaryWeight,
        double effectiveWeight,
        boolean canaryApplied
) {
}
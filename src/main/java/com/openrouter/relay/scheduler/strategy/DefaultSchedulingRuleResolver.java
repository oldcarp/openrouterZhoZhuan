package com.openrouter.relay.scheduler.strategy;

/**
 * 未接入运维配置时的默认解析器：使用规则实现自带的权重且不启用灰度。
 */
public final class DefaultSchedulingRuleResolver implements SchedulingRuleResolver {

    public static final DefaultSchedulingRuleResolver INSTANCE = new DefaultSchedulingRuleResolver();

    private DefaultSchedulingRuleResolver() {
    }

    @Override
    public ResolvedScoringRule resolve(String ruleName, double defaultWeight, SchedulingContext context) {
        double weight = Double.isFinite(defaultWeight) ? Math.max(0.0D, defaultWeight) : 0.0D;
        return new ResolvedScoringRule(true, weight, weight, weight, false);
    }

    @Override
    public int canaryBucket(SchedulingContext context) {
        return CanaryBuckets.bucket(context);
    }
}
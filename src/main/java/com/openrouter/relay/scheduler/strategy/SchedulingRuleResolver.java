package com.openrouter.relay.scheduler.strategy;

/**
 * 解析评分规则在当前请求中的有效权重，并给出稳定的灰度分桶。
 */
public interface SchedulingRuleResolver {

    ResolvedScoringRule resolve(String ruleName, double defaultWeight, SchedulingContext context);

    int canaryBucket(SchedulingContext context);
}
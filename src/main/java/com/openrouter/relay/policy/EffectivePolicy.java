package com.openrouter.relay.policy;

/**
 * 解析继承后的有效策略。dailyTokenLimit / requestWindowLimit 为 0 表示不限制；
 * schedulingPriorityLimit 越小限制越严格；schedulingWeight 为请求权重乘数。
 */
public record EffectivePolicy(
        int dailyTokenLimit,
        int requestWindowLimit,
        int schedulingPriorityLimit,
        double schedulingWeight
) {
}
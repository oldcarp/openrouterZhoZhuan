package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.model.ModelInfo;

/**
 * 可插拔调度评分规则。返回 0..1，数值越小越优先；总分为 weight * score 之和。
 */
public interface ModelScoringRule {

    String name();

    double weight();

    double score(ModelInfo model, SchedulingContext context, int usedToday);
}
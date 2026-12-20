package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.QuotaLedger;

import java.util.List;

/**
 * 支持返回完整评分过程的调度策略扩展。
 */
public interface ExplainableSchedulerStrategy extends ContextAwareSchedulerStrategy {

    SchedulingExplanation explain(List<ModelInfo> candidates, QuotaLedger quotaLedger, String apiKeyId,
                                  SchedulingContext context);
}
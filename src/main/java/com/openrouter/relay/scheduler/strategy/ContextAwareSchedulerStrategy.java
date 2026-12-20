package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.QuotaLedger;

import java.util.List;

/**
 * 调度策略扩展接口。原有 SchedulerStrategy 保持不变，实现方可根据上下文做更精细选择。
 */
public interface ContextAwareSchedulerStrategy extends SchedulerStrategy {

    ModelInfo choose(List<ModelInfo> candidates, QuotaLedger quotaLedger, String apiKeyId,
                     SchedulingContext context);
}
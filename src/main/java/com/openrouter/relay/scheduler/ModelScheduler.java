package com.openrouter.relay.scheduler;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.scheduler.strategy.SchedulerStrategy;

import java.util.List;

public class ModelScheduler {

    private final SchedulerStrategy schedulerStrategy;
    private final ModelRegistry modelRegistry;
    private final QuotaLedger quotaLedger;

    public ModelScheduler(SchedulerStrategy schedulerStrategy, ModelRegistry modelRegistry, QuotaLedger quotaLedger) {
        this.schedulerStrategy = schedulerStrategy;
        this.modelRegistry = modelRegistry;
        this.quotaLedger = quotaLedger;
    }

    public ModelInfo choose(String pool, String apiKeyId, int tokenEstimate) {
        List<ModelInfo> candidates = modelRegistry.listByPool(pool);
        return schedulerStrategy.choose(candidates, quotaLedger, apiKeyId, tokenEstimate);
    }

    public ModelRegistry registry() {
        return modelRegistry;
    }

    public QuotaLedger quotaLedger() {
        return quotaLedger;
    }
}

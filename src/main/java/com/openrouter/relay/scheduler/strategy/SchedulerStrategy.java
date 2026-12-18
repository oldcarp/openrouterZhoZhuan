package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.QuotaLedger;

import java.util.List;

public interface SchedulerStrategy {

    ModelInfo choose(List<ModelInfo> candidates, QuotaLedger quotaLedger, String apiKeyId, int tokenEstimate);

    ModelInfo choose(List<ModelInfo> candidates, QuotaLedger quotaLedger, String apiKeyId,
                     int tokenEstimate, int requiredPriority, double requestWeight);
}
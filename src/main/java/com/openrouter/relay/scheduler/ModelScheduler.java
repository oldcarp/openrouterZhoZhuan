package com.openrouter.relay.scheduler;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.policy.EffectivePolicy;
import com.openrouter.relay.policy.PolicyResolver;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.scheduler.strategy.ContextAwareSchedulerStrategy;
import com.openrouter.relay.scheduler.strategy.ExplainableSchedulerStrategy;
import com.openrouter.relay.scheduler.strategy.SchedulerStrategy;
import com.openrouter.relay.scheduler.strategy.SchedulingContext;
import com.openrouter.relay.scheduler.strategy.SchedulingExplanation;
import com.openrouter.relay.scheduler.strategy.SchedulingHints;

import java.util.List;

public class ModelScheduler {

    private final SchedulerStrategy schedulerStrategy;
    private final ModelRegistry modelRegistry;
    private final QuotaLedger quotaLedger;
    private final PolicyResolver policyResolver;

    public ModelScheduler(SchedulerStrategy schedulerStrategy, ModelRegistry modelRegistry, QuotaLedger quotaLedger) {
        this(schedulerStrategy, modelRegistry, quotaLedger, null);
    }

    public ModelScheduler(SchedulerStrategy schedulerStrategy,
                          ModelRegistry modelRegistry,
                          QuotaLedger quotaLedger,
                          PolicyResolver policyResolver) {
        this.schedulerStrategy = schedulerStrategy;
        this.modelRegistry = modelRegistry;
        this.quotaLedger = quotaLedger;
        this.policyResolver = policyResolver;
    }

    public ModelInfo choose(String pool, String apiKeyId, int tokenEstimate) {
        return chooseForRequest(pool, apiKeyId, tokenEstimate, null, null);
    }

    public ModelInfo choose(String pool, String apiKeyId, int tokenEstimate, int requiredPriority, double requestWeight) {
        List<ModelInfo> candidates = modelRegistry.listByPool(pool);
        return schedulerStrategy.choose(candidates, quotaLedger, apiKeyId, tokenEstimate, requiredPriority, requestWeight);
    }

    public ModelInfo chooseForRequest(String pool, String apiKeyId, int tokenEstimate,
                                      Integer requestedPriority, Double requestedWeight) {
        return chooseForRequest(pool, apiKeyId, tokenEstimate, requestedPriority, requestedWeight,
                SchedulingHints.defaults());
    }

    public ModelInfo chooseForRequest(String pool, String apiKeyId, int tokenEstimate,
                                      Integer requestedPriority, Double requestedWeight,
                                      SchedulingHints hints) {
        SchedulingContext context = contextForRequest(pool, apiKeyId, tokenEstimate,
                requestedPriority, requestedWeight, hints);
        if (schedulerStrategy instanceof ContextAwareSchedulerStrategy contextAware) {
            List<ModelInfo> candidates = modelRegistry.listByPool(pool);
            return contextAware.choose(candidates, quotaLedger, apiKeyId, context);
        }
        return choose(pool, apiKeyId, tokenEstimate,
                context.requiredPriority(), context.requestWeight());
    }

    public SchedulingExplanation explainForRequest(String pool, String apiKeyId, int tokenEstimate,
                                                    Integer requestedPriority, Double requestedWeight,
                                                    SchedulingHints hints) {
        if (!(schedulerStrategy instanceof ExplainableSchedulerStrategy explainable)) {
            throw ApiException.unavailable("当前调度策略不支持运行时解释");
        }
        SchedulingContext context = contextForRequest(pool, apiKeyId, tokenEstimate,
                requestedPriority, requestedWeight, hints);
        List<ModelInfo> candidates = modelRegistry.listByPool(pool);
        return explainable.explain(candidates, quotaLedger, apiKeyId, context);
    }

    public int effectivePriority(String apiKeyId, Integer requestedPriority) {
        EffectivePolicy policy = effectivePolicy(apiKeyId);
        int policyLimit = policy.schedulingPriorityLimit();
        if (requestedPriority == null) {
            return policyLimit;
        }
        return Math.min(Math.max(0, requestedPriority), policyLimit);
    }

    public double effectiveWeight(String apiKeyId, Double requestedWeight) {
        double requested = requestedWeight == null ? 1.0D : Math.max(0.1D, requestedWeight);
        return requested * effectivePolicy(apiKeyId).schedulingWeight();
    }

    public ModelRegistry registry() {
        return modelRegistry;
    }

    public QuotaLedger quotaLedger() {
        return quotaLedger;
    }

    private SchedulingContext contextForRequest(String pool, String apiKeyId, int tokenEstimate,
                                                Integer requestedPriority, Double requestedWeight,
                                                SchedulingHints hints) {
        int priorityLimit = effectivePriority(apiKeyId, requestedPriority);
        double weight = effectiveWeight(apiKeyId, requestedWeight);
        SchedulingHints resolvedHints = hints == null ? SchedulingHints.defaults() : hints;
        int outputTokens = resolvedHints.maxOutputTokens() == null
                ? 0 : Math.max(0, resolvedHints.maxOutputTokens());
        long requiredContext = (long) tokenEstimate + outputTokens;
        int requiredContextTokens = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, requiredContext));
        return new SchedulingContext(pool, apiKeyId, tokenEstimate,
                priorityLimit, weight, requiredContextTokens, resolvedHints.requestType());
    }

    private EffectivePolicy effectivePolicy(String apiKeyId) {
        if (policyResolver != null) {
            return policyResolver.resolveForApiKey(apiKeyId);
        }
        return new EffectivePolicy(0, 0, 0, 1.0D);
    }
}
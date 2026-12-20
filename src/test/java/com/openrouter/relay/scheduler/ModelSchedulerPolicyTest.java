package com.openrouter.relay.scheduler;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.policy.EffectivePolicy;
import com.openrouter.relay.policy.PolicyResolver;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.scheduler.strategy.SchedulerStrategy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelSchedulerPolicyTest {

    @Test
    void appliesPolicyPriorityCapAndWeightMultiplierToAutomaticRouting() {
        SchedulerStrategy strategy = mock(SchedulerStrategy.class);
        ModelRegistry registry = mock(ModelRegistry.class);
        QuotaLedger ledger = mock(QuotaLedger.class);
        PolicyResolver policies = mock(PolicyResolver.class);
        when(policies.resolveForApiKey("key-1"))
                .thenReturn(new EffectivePolicy(1_000, 5, 2, 2.5D));
        ModelInfo chosen = ModelInfo.builder().id("model-1").priority("2").build();
        List<ModelInfo> candidates = List.of(chosen);
        when(registry.listByPool("text")).thenReturn(candidates);
        when(strategy.choose(eq(candidates), eq(ledger), eq("key-1"), eq(10), eq(2), eq(5.0D)))
                .thenReturn(chosen);
        ModelScheduler scheduler = new ModelScheduler(strategy, registry, ledger, policies);

        ModelInfo result = scheduler.chooseForRequest("text", "key-1", 10, 9, 2.0D);

        assertThat(result).isSameAs(chosen);
        verify(strategy).choose(candidates, ledger, "key-1", 10, 2, 5.0D);
    }

    @Test
    void requestedPriorityCanOnlyNarrowPolicyEntitlement() {
        ModelRegistry registry = mock(ModelRegistry.class);
        QuotaLedger ledger = mock(QuotaLedger.class);
        PolicyResolver policies = mock(PolicyResolver.class);
        when(policies.resolveForApiKey("key-1"))
                .thenReturn(new EffectivePolicy(1_000, 0, 3, 1.0D));
        ModelScheduler scheduler = new ModelScheduler(mock(SchedulerStrategy.class), registry, ledger, policies);

        assertThat(scheduler.effectivePriority("key-1", null)).isEqualTo(3);
        assertThat(scheduler.effectivePriority("key-1", 1)).isEqualTo(1);
        assertThat(scheduler.effectivePriority("key-1", 9)).isEqualTo(3);
    }
}
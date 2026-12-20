package com.openrouter.relay.scheduler;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.scheduler.strategy.ContextAwareSchedulerStrategy;
import com.openrouter.relay.scheduler.strategy.RequestType;
import com.openrouter.relay.scheduler.strategy.SchedulingContext;
import com.openrouter.relay.scheduler.strategy.SchedulingHints;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelSchedulerContextTest {

    @Test
    void passesRequestTypeAndRequiredContextToContextAwareStrategy() {
        ContextAwareSchedulerStrategy strategy = mock(ContextAwareSchedulerStrategy.class);
        ModelRegistry registry = mock(ModelRegistry.class);
        QuotaLedger ledger = mock(QuotaLedger.class);
        ModelInfo chosen = ModelInfo.builder().id("tools-model").build();
        List<ModelInfo> candidates = List.of(chosen);
        when(registry.listByPool("text")).thenReturn(candidates);
        when(strategy.choose(eq(candidates), eq(ledger), eq("key-1"), any(SchedulingContext.class)))
                .thenReturn(chosen);
        ModelScheduler scheduler = new ModelScheduler(strategy, registry, ledger);
        SchedulingHints hints = new SchedulingHints(true, false, 500);

        ModelInfo result = scheduler.chooseForRequest("text", "key-1", 200, null, null, hints);

        assertThat(result).isSameAs(chosen);
        ArgumentCaptor<SchedulingContext> captor = ArgumentCaptor.forClass(SchedulingContext.class);
        verify(strategy).choose(eq(candidates), eq(ledger), eq("key-1"), captor.capture());
        SchedulingContext context = captor.getValue();
        assertThat(context.requestType()).isEqualTo(RequestType.TOOL_CALL);
        assertThat(context.tokenEstimate()).isEqualTo(200);
        assertThat(context.requiredContextTokens()).isEqualTo(700);
    }
}
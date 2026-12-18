package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.quota.ledger.QuotaUsageEntity;
import com.openrouter.relay.quota.ledger.QuotaUsageRepository;
import com.openrouter.relay.quota.ledger.SqliteQuotaLedger;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QuotaHealthSchedulerStrategyPriorityWeightTest {

    @Test
    void appliesPriorityFilterAndWeightToQuotaSort() {
        QuotaHealthSchedulerStrategy strategy = new QuotaHealthSchedulerStrategy();
        QuotaUsageRepository repository = mock(QuotaUsageRepository.class);
        when(repository.findByApiKeyIdAndModelIdAndDate(any(), any(), any()))
                .thenAnswer(invocation -> java.util.Optional.of(quotaState(invocation.getArgument(1), invocation.getArgument(1).equals("low") ? 100 : 0)));
        when(repository.findByApiKeyIdAndDate(any(), any())).thenReturn(List.of());
        when(repository.save(any(QuotaUsageEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        QuotaLedger quotaLedger = new SqliteQuotaLedger(repository);
        ModelInfo low = ModelInfo.builder().id("low").healthScore(100.0).priority("1").build();
        ModelInfo high = ModelInfo.builder().id("high").healthScore(90.0).priority("2").build();

        ModelInfo chosen = strategy.choose(List.of(low, high), quotaLedger, "key", 1, 1, 1.0D);

        assertThat(chosen.getId()).isEqualTo("low");
    }

    private QuotaUsageEntity quotaState(String modelId, int used) {
        QuotaUsageEntity entity = new QuotaUsageEntity();
        entity.setId(modelId);
        entity.setApiKeyId("key");
        entity.setModelId(modelId);
        entity.setDate(LocalDate.now());
        entity.setUsedTokens(used);
        entity.setTokenLimit(1_000_000_000);
        entity.setRequestWindowUsed(0);
        entity.setRequestWindowLimit(0);
        return entity;
    }
}
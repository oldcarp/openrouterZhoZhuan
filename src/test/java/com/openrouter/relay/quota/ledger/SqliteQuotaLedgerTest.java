package com.openrouter.relay.quota.ledger;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SqliteQuotaLedgerTest {

    @Test
    void recordsQuotaInSqlite() {
        QuotaUsageRepository repository = mock(QuotaUsageRepository.class);
        QuotaUsageEntity entity = new QuotaUsageEntity();
        entity.setApiKeyId("key-1");
        entity.setModelId("model-a");
        entity.setDate(java.time.LocalDate.now());
        entity.setUsedTokens(0);
        entity.setTokenLimit(1000);
        entity.setRequestWindowUsed(0);
        entity.setRequestWindowLimit(0);
        when(repository.findByApiKeyIdAndModelIdAndDate("key-1", "model-a", java.time.LocalDate.now()))
                .thenReturn(java.util.Optional.of(entity));
        when(repository.save(any(QuotaUsageEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        SqliteQuotaLedger ledger = new SqliteQuotaLedger(repository);

        assertThat(ledger.hasQuota("key-1", "model-a", 100)).isTrue();
        ledger.record("key-1", "model-a", 120);
        assertThat(ledger.used("key-1", "model-a")).isEqualTo(120);
    }
}
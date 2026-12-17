package com.openrouter.relay.quota;

import com.openrouter.relay.quota.ledger.InMemoryQuotaLedger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InMemoryQuotaLedgerTest {

    @Test
    void shouldRespectDailyTokenLimit() {
        InMemoryQuotaLedger ledger = new InMemoryQuotaLedger(1_000, 0);
        assertTrue(ledger.hasQuota("key-1", "model-a", 100));
        ledger.record("key-1", "model-a", 800);
        assertFalse(ledger.hasQuota("key-1", "model-a", 300));
        assertTrue(ledger.hasQuota("key-2", "model-b", 100));
    }
}
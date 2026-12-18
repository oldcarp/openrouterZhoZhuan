package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.quota.ledger.PerApiKeyQuotaLedger;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QuotaHealthSchedulerStrategyRateLimitTest {

    @Test
    void skipsModelsInRateLimitCooldown() {
        QuotaHealthSchedulerStrategy strategy = new QuotaHealthSchedulerStrategy();
        QuotaLedger quotaLedger = new PerApiKeyQuotaLedger();
        ModelInfo cooling = ModelInfo.builder().id("cooling").healthScore(100.0)
                .rateLimitedUntil(LocalDateTime.now().plusMinutes(1)).build();
        ModelInfo available = ModelInfo.builder().id("available").healthScore(50.0).build();

        ModelInfo chosen = strategy.choose(List.of(cooling, available), quotaLedger, "key", 1);

        assertThat(chosen.getId()).isEqualTo("available");
    }
}
package com.openrouter.relay.quota.ledger;

import com.openrouter.relay.quota.QuotaLedger;

import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class PerApiKeyQuotaLedger implements QuotaLedger {

    private final Map<String, QuotaState> states = new ConcurrentHashMap<>();
    private final int defaultDailyTokenLimit;
    private final int defaultRequestWindowLimit;

    public PerApiKeyQuotaLedger() {
        this(1_000_000_000, 0);
    }

    public PerApiKeyQuotaLedger(int defaultDailyTokenLimit, int defaultRequestWindowLimit) {
        this.defaultDailyTokenLimit = defaultDailyTokenLimit;
        this.defaultRequestWindowLimit = defaultRequestWindowLimit;
    }

    @Override
    public boolean hasQuota(String apiKeyId, String modelId, int tokens) {
        QuotaState state = state(apiKeyId, modelId);
        return !state.quotaExhausted()
                && !state.requestLimitReached()
                && state.usedToday() + Math.max(tokens, 0) <= state.limitToday();
    }

    @Override
    public void record(String apiKeyId, String modelId, int tokens) {
        QuotaState state = state(apiKeyId, modelId);
        states.computeIfPresent(state.apiKeyId() + '\u0000' + state.modelId(), (key, current) -> new QuotaState(
                state.apiKeyId(),
                state.modelId(),
                current.date(),
                Math.min(current.limitToday(), Math.max(0, current.usedToday() + Math.max(tokens, 0))),
                current.limitToday(),
                current.requestWindowUsed() + 1,
                current.requestWindowLimit()
        ));
    }

    @Override
    public int used(String apiKeyId) {
        return states.values().stream()
                .filter(state -> state.apiKeyId().equals(apiKeyId))
                .mapToInt(QuotaState::usedToday)
                .sum();
    }

    @Override
    public int used(String apiKeyId, String modelId) {
        return state(apiKeyId, modelId).usedToday();
    }

    @Override
    public int limit(String apiKeyId, String modelId) {
        return state(apiKeyId, modelId).limitToday();
    }

    private QuotaState state(String apiKeyId, String modelId) {
        String composite = apiKeyId + '\u0000' + modelId;
        LocalDate today = LocalDate.now();
        return states.compute(composite, (key, current) -> current == null
                        || !current.date().equals(today)
                        || current.apiKeyId() == null
                        || current.modelId() == null
                        ? new QuotaState(apiKeyId, modelId, today, 0, defaultDailyTokenLimit, 0, defaultRequestWindowLimit)
                        : current);
    }
}

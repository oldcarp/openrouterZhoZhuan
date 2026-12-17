package com.openrouter.relay.quota.ledger;

import com.openrouter.relay.quota.QuotaLedger;
import org.springframework.beans.factory.annotation.Value;

import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 已由 PerApiKeyQuotaLedger 替代；保留以兼容旧测试和手动装配。
 */
@Deprecated(forRemoval = true)
public class InMemoryQuotaLedger implements QuotaLedger {

    private final Map<String, QuotaState> states = new ConcurrentHashMap<>();
    private final int dailyTokenLimit;
    private final int requestWindowLimit;

    public InMemoryQuotaLedger(
            @Value("${relay.quota.default-daily-token-limit:200000000}") int dailyTokenLimit,
            @Value("${relay.quota.default-request-window-limit:0}") int requestWindowLimit) {
        this.dailyTokenLimit = dailyTokenLimit;
        this.requestWindowLimit = requestWindowLimit;
    }

    @Override
    public boolean hasQuota(String apiKeyId, String modelId, int tokens) {
        QuotaState state = state(apiKeyId, modelId);
        return state.usedToday() + Math.max(tokens, 0) <= state.limitToday();
    }

    @Override
    public void record(String apiKeyId, String modelId, int tokens) {
        QuotaState state = state(apiKeyId, modelId);
        states.computeIfPresent(state.apiKeyId() + '\u0000' + state.modelId(), (key, current) -> new QuotaState(
                state.apiKeyId(), state.modelId(), current.date(),
                Math.min(current.limitToday(), Math.max(0, current.usedToday() + Math.max(tokens, 0))),
                current.limitToday(), current.requestWindowUsed() + 1, current.requestWindowLimit()));
    }

    @Override
    public int used(String apiKeyId) {
        return states.values().stream().filter(state -> state.apiKeyId().equals(apiKeyId)).mapToInt(QuotaState::usedToday).sum();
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
        return states.compute(composite, (key, current) -> current == null || !current.date().equals(LocalDate.now())
                ? new QuotaState(apiKeyId, modelId, LocalDate.now(), 0, dailyTokenLimit, 0, requestWindowLimit)
                : current);
    }
}

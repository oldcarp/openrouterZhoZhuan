package com.openrouter.relay.quota.ledger;

import com.openrouter.relay.quota.QuotaLedger;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public class SqliteQuotaLedger implements QuotaLedger {

    private final QuotaUsageRepository repository;
    private final int defaultDailyTokenLimit;
    private final int defaultRequestWindowLimit;

    public SqliteQuotaLedger(QuotaUsageRepository repository) {
        this(repository, 1_000_000_000, 0);
    }

    public SqliteQuotaLedger(QuotaUsageRepository repository, int defaultDailyTokenLimit, int defaultRequestWindowLimit) {
        this.repository = repository;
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
        QuotaUsageEntity entity = entity(apiKeyId, modelId);
        int used = Math.min(entity.getTokenLimit(), Math.max(0, entity.getUsedTokens() + Math.max(tokens, 0)));
        entity.setUsedTokens(used);
        entity.setRequestWindowUsed(Math.max(0, entity.getRequestWindowUsed() + 1));
        repository.save(entity);
    }

    @Override
    public int used(String apiKeyId) {
        LocalDate today = LocalDate.now();
        return repository.findByApiKeyIdAndDate(apiKeyId, today).stream()
                .mapToInt(QuotaUsageEntity::getUsedTokens)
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
        QuotaUsageEntity entity = entity(apiKeyId, modelId);
        return new QuotaState(entity.getApiKeyId(), entity.getModelId(), entity.getDate(),
                entity.getUsedTokens(), entity.getTokenLimit(),
                entity.getRequestWindowUsed(), entity.getRequestWindowLimit());
    }

    private QuotaUsageEntity entity(String apiKeyId, String modelId) {
        LocalDate today = LocalDate.now();
        QuotaUsageEntity entity = repository.findByApiKeyIdAndModelIdAndDate(apiKeyId, modelId, today)
                .orElseGet(() -> {
                    QuotaUsageEntity created = new QuotaUsageEntity();
                    created.setId(UUID.randomUUID().toString());
                    created.setApiKeyId(apiKeyId);
                    created.setModelId(modelId);
                    created.setDate(today);
                    created.setUsedTokens(0);
                    created.setTokenLimit(defaultDailyTokenLimit);
                    created.setRequestWindowUsed(0);
                    created.setRequestWindowLimit(defaultRequestWindowLimit);
                    return created;
                });
        return entity;
    }
}
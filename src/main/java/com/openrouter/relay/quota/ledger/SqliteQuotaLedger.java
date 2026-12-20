package com.openrouter.relay.quota.ledger;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.policy.EffectivePolicy;
import com.openrouter.relay.policy.PolicyResolver;
import com.openrouter.relay.quota.QuotaLedger;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;

public class SqliteQuotaLedger implements QuotaLedger {

    private final QuotaUsageRepository repository;
    private final JdbcTemplate jdbcTemplate;
    private final int defaultDailyTokenLimit;
    private final int defaultRequestWindowLimit;
    private final PolicyResolver policyResolver;

    public SqliteQuotaLedger(QuotaUsageRepository repository) {
        this(repository, null, 1_000_000_000, 0, null);
    }

    public SqliteQuotaLedger(QuotaUsageRepository repository, int defaultDailyTokenLimit, int defaultRequestWindowLimit) {
        this(repository, null, defaultDailyTokenLimit, defaultRequestWindowLimit, null);
    }

    public SqliteQuotaLedger(QuotaUsageRepository repository,
                             JdbcTemplate jdbcTemplate,
                             int defaultDailyTokenLimit,
                             int defaultRequestWindowLimit) {
        this(repository, jdbcTemplate, defaultDailyTokenLimit, defaultRequestWindowLimit, null);
    }

    public SqliteQuotaLedger(QuotaUsageRepository repository,
                             JdbcTemplate jdbcTemplate,
                             int defaultDailyTokenLimit,
                             int defaultRequestWindowLimit,
                             PolicyResolver policyResolver) {
        this.repository = repository;
        this.jdbcTemplate = jdbcTemplate;
        this.defaultDailyTokenLimit = defaultDailyTokenLimit;
        this.defaultRequestWindowLimit = defaultRequestWindowLimit;
        this.policyResolver = policyResolver;
    }

    @Override
    public boolean hasQuota(String apiKeyId, String modelId, int tokens) {
        EffectivePolicy policy = effectivePolicy(apiKeyId);
        LocalDate today = LocalDate.now();
        int totalUsed = used(apiKeyId);
        int totalRequests = requestCount(apiKeyId, today);
        boolean tokenAvailable = policy.dailyTokenLimit() <= 0
                || totalUsed + Math.max(tokens, 0) <= policy.dailyTokenLimit();
        boolean requestAvailable = policy.requestWindowLimit() <= 0
                || totalRequests < policy.requestWindowLimit();
        return tokenAvailable && requestAvailable;
    }

    @Override
    public void record(String apiKeyId, String modelId, int tokens) {
        int safeTokens = Math.max(tokens, 0);
        EffectivePolicy policy = effectivePolicy(apiKeyId);
        if (jdbcTemplate != null) {
            recordAtomically(apiKeyId, modelId, safeTokens, policy);
            return;
        }
        QuotaUsageEntity entity = entity(apiKeyId, modelId, LocalDate.now(), policy);
        int used = policy.dailyTokenLimit() > 0
                ? Math.min(policy.dailyTokenLimit(), Math.max(0, entity.getUsedTokens() + safeTokens))
                : Math.max(0, entity.getUsedTokens() + safeTokens);
        entity.setUsedTokens(used);
        entity.setTokenLimit(policy.dailyTokenLimit());
        entity.setRequestWindowUsed(Math.max(0, entity.getRequestWindowUsed() + 1));
        entity.setRequestWindowLimit(policy.requestWindowLimit());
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
        return state(apiKeyId, modelId, effectivePolicy(apiKeyId)).usedToday();
    }

    @Override
    public int limit(String apiKeyId, String modelId) {
        return effectivePolicy(apiKeyId).dailyTokenLimit();
    }

    private void recordAtomically(String apiKeyId, String modelId, int tokens, EffectivePolicy policy) {
        LocalDate today = LocalDate.now();
        ensureRow(apiKeyId, modelId, today, policy);
        int updated = increment(apiKeyId, modelId, today, tokens, policy);
        if (updated == 0) {
            ensureRow(apiKeyId, modelId, today, policy);
            updated = increment(apiKeyId, modelId, today, tokens, policy);
        }
        if (updated == 0) {
            throw ApiException.upstream("额度记录失败");
        }
    }

    private int increment(String apiKeyId, String modelId, LocalDate today,
                          int tokens, EffectivePolicy policy) {
        return jdbcTemplate.update(
                "UPDATE api_key_quotas SET "
                        + "token_limit = ?, request_window_limit = ?, "
                        + "used_tokens = CASE "
                        + "WHEN ? = 0 THEN used_tokens + ? "
                        + "WHEN used_tokens + ? > ? THEN ? "
                        + "ELSE used_tokens + ? END, "
                        + "request_window_used = request_window_used + 1 "
                        + "WHERE api_key_id = ? AND model_id = ? AND date = ?",
                policy.dailyTokenLimit(), policy.requestWindowLimit(),
                policy.dailyTokenLimit(), tokens,
                tokens, policy.dailyTokenLimit(), policy.dailyTokenLimit(), tokens,
                apiKeyId, modelId, Date.valueOf(today));
    }

    private void ensureRow(String apiKeyId, String modelId, LocalDate today, EffectivePolicy policy) {
        Date sqlDate = Date.valueOf(today);
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM api_key_quotas "
                        + "WHERE api_key_id = ? AND model_id = ? AND date = ?",
                Integer.class, apiKeyId, modelId, sqlDate);
        if (count != null && count > 0) {
            return;
        }
        try {
            jdbcTemplate.update(
                    "INSERT INTO api_key_quotas(id, api_key_id, model_id, date, used_tokens, "
                            + "token_limit, request_window_used, request_window_limit) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    deterministicId(apiKeyId, modelId, today), apiKeyId, modelId, sqlDate,
                    0, policy.dailyTokenLimit(), 0, policy.requestWindowLimit());
        } catch (DataAccessException race) {
            Integer afterRace = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM api_key_quotas "
                            + "WHERE api_key_id = ? AND model_id = ? AND date = ?",
                    Integer.class, apiKeyId, modelId, sqlDate);
            if (afterRace == null || afterRace == 0) {
                throw race;
            }
        }
    }

    private QuotaState state(String apiKeyId, String modelId, EffectivePolicy policy) {
        QuotaUsageEntity entity = entity(apiKeyId, modelId, LocalDate.now(), policy);
        return new QuotaState(entity.getApiKeyId(), entity.getModelId(), entity.getDate(),
                entity.getUsedTokens(), policy.dailyTokenLimit(),
                entity.getRequestWindowUsed(), policy.requestWindowLimit());
    }

    private QuotaUsageEntity entity(String apiKeyId, String modelId, LocalDate today, EffectivePolicy policy) {
        return repository.findByApiKeyIdAndModelIdAndDate(apiKeyId, modelId, today)
                .orElseGet(() -> {
                    QuotaUsageEntity created = new QuotaUsageEntity();
                    created.setId(deterministicId(apiKeyId, modelId, today));
                    created.setApiKeyId(apiKeyId);
                    created.setModelId(modelId);
                    created.setDate(today);
                    created.setUsedTokens(0);
                    created.setTokenLimit(policy.dailyTokenLimit());
                    created.setRequestWindowUsed(0);
                    created.setRequestWindowLimit(policy.requestWindowLimit());
                    return created;
                });
    }

    private EffectivePolicy effectivePolicy(String apiKeyId) {
        if (policyResolver != null) {
            return policyResolver.resolveForApiKey(apiKeyId);
        }
        return new EffectivePolicy(defaultDailyTokenLimit, defaultRequestWindowLimit, 0, 1.0D);
    }

    private int requestCount(String apiKeyId, LocalDate today) {
        return repository.findByApiKeyIdAndDate(apiKeyId, today).stream()
                .mapToInt(QuotaUsageEntity::getRequestWindowUsed)
                .sum();
    }

    private String deterministicId(String apiKeyId, String modelId, LocalDate date) {
        String source = apiKeyId + '\u0000' + modelId + '\u0000' + date;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }
}
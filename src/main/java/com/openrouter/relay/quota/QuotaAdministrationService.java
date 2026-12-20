package com.openrouter.relay.quota;

import com.openrouter.relay.auth.ApiKeyManagementService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.policy.EffectivePolicy;
import com.openrouter.relay.policy.PolicyService;
import com.openrouter.relay.quota.ledger.QuotaUsageEntity;
import com.openrouter.relay.quota.ledger.QuotaUsageRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;

@Service
public class QuotaAdministrationService {

    private final ApiKeyManagementService apiKeyManagementService;
    private final PolicyService policyService;
    private final QuotaUsageRepository quotaUsageRepository;
    private final JdbcTemplate jdbcTemplate;

    public QuotaAdministrationService(ApiKeyManagementService apiKeyManagementService,
                                      PolicyService policyService,
                                      QuotaUsageRepository quotaUsageRepository,
                                      JdbcTemplate jdbcTemplate) {
        this.apiKeyManagementService = apiKeyManagementService;
        this.policyService = policyService;
        this.quotaUsageRepository = quotaUsageRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public QuotaSnapshot snapshot(String apiKeyId) {
        apiKeyManagementService.find(apiKeyId);
        EffectivePolicy policy = policyService.resolveForApiKey(apiKeyId);
        List<QuotaUsageEntity> rows = quotaUsageRepository.findByApiKeyIdAndDate(apiKeyId, LocalDate.now());
        int used = rows.stream().mapToInt(QuotaUsageEntity::getUsedTokens).sum();
        int requests = rows.stream().mapToInt(QuotaUsageEntity::getRequestWindowUsed).sum();
        return new QuotaSnapshot(apiKeyId, policy, used, requests, rows);
    }

    @Transactional
    public QuotaSnapshot adjust(String apiKeyId, Integer dailyTokenLimit, Integer requestWindowLimit,
                                boolean resetToday) {
        apiKeyManagementService.find(apiKeyId);
        if (dailyTokenLimit == null && requestWindowLimit == null && !resetToday) {
            throw ApiException.badRequest("必须调整额度或指定 resetToday=true");
        }
        if (dailyTokenLimit != null || requestWindowLimit != null) {
            policyService.updateQuotaLimits(apiKeyId, dailyTokenLimit, requestWindowLimit);
        }
        if (resetToday) {
            jdbcTemplate.update("DELETE FROM api_key_quotas WHERE api_key_id = ? AND date = ?",
                    apiKeyId, Date.valueOf(LocalDate.now()));
        }
        return snapshot(apiKeyId);
    }

    public record QuotaSnapshot(
            String apiKeyId,
            EffectivePolicy effectivePolicy,
            int totalUsedTokens,
            int totalRequests,
            List<QuotaUsageEntity> items
    ) {
    }
}
package com.openrouter.relay.quota;

import com.openrouter.relay.auth.ApiKeyManagementService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.policy.EffectivePolicy;
import com.openrouter.relay.policy.PolicyService;
import com.openrouter.relay.policy.RelayPolicyEntity;
import com.openrouter.relay.quota.ledger.QuotaUsageEntity;
import com.openrouter.relay.quota.ledger.QuotaUsageRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QuotaAdministrationServiceTest {

    private final ApiKeyManagementService apiKeyService = mock(ApiKeyManagementService.class);
    private final PolicyService policyService = mock(PolicyService.class);
    private final QuotaUsageRepository usageRepository = mock(QuotaUsageRepository.class);
    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final QuotaAdministrationService service = new QuotaAdministrationService(
            apiKeyService, policyService, usageRepository, jdbcTemplate);

    @Test
    void snapshotAggregatesTodayUsageAndEffectivePolicy() {
        when(apiKeyService.find("key-1")).thenReturn(new ApiKeyEntity());
        when(policyService.resolveForApiKey("key-1"))
                .thenReturn(new EffectivePolicy(1_000, 5, 2, 1.5D));
        when(usageRepository.findByApiKeyIdAndDate(eq("key-1"), any(LocalDate.class)))
                .thenReturn(List.of(usage("model-a", 100, 2), usage("model-b", 50, 1)));

        QuotaAdministrationService.QuotaSnapshot snapshot = service.snapshot("key-1");

        assertThat(snapshot.effectivePolicy().dailyTokenLimit()).isEqualTo(1_000);
        assertThat(snapshot.totalUsedTokens()).isEqualTo(150);
        assertThat(snapshot.totalRequests()).isEqualTo(3);
        assertThat(snapshot.items()).hasSize(2);
    }

    @Test
    void adjustUpdatesPolicyAndResetsTodayUsage() {
        when(apiKeyService.find("key-1")).thenReturn(new ApiKeyEntity());
        when(policyService.resolveForApiKey("key-1"))
                .thenReturn(new EffectivePolicy(200, 4, 0, 1.0D));
        when(policyService.updateQuotaLimits("key-1", 200, 4)).thenReturn(new RelayPolicyEntity());
        when(usageRepository.findByApiKeyIdAndDate(eq("key-1"), any(LocalDate.class)))
                .thenReturn(List.of());

        QuotaAdministrationService.QuotaSnapshot snapshot = service.adjust("key-1", 200, 4, true);

        assertThat(snapshot.totalUsedTokens()).isZero();
        assertThat(snapshot.effectivePolicy().requestWindowLimit()).isEqualTo(4);
        verify(policyService).updateQuotaLimits("key-1", 200, 4);
        verify(jdbcTemplate).update(eq("DELETE FROM api_key_quotas WHERE api_key_id = ? AND date = ?"),
                eq("key-1"), any(java.sql.Date.class));
    }

    @Test
    void adjustRequiresAtLeastOneOperation() {
        when(apiKeyService.find("key-1")).thenReturn(new ApiKeyEntity());

        assertThatThrownBy(() -> service.adjust("key-1", null, null, false))
                .isInstanceOf(ApiException.class);
    }

    private QuotaUsageEntity usage(String modelId, int tokens, int requests) {
        QuotaUsageEntity entity = new QuotaUsageEntity();
        entity.setModelId(modelId);
        entity.setUsedTokens(tokens);
        entity.setTokenLimit(1_000);
        entity.setRequestWindowUsed(requests);
        entity.setRequestWindowLimit(5);
        return entity;
    }
}
package com.openrouter.relay.policy;

import com.openrouter.relay.auth.ApiKeyRepository;
import com.openrouter.relay.auth.UserRepository;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PolicyServiceTest {

    private final RelayPolicyRepository policyRepository = mock(RelayPolicyRepository.class);
    private final ApiKeyRepository apiKeyRepository = mock(ApiKeyRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final Map<String, RelayPolicyEntity> policies = new LinkedHashMap<>();
    private PolicyService service;

    @BeforeEach
    void setUp() {
        when(policyRepository.findByScopeTypeAndScopeId(any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(
                        policies.get(key(invocation.getArgument(0), invocation.getArgument(1)))));
        when(policyRepository.findAllByOrderByScopeTypeAscScopeIdAsc())
                .thenAnswer(invocation -> new ArrayList<>(policies.values()));
        when(policyRepository.save(any(RelayPolicyEntity.class))).thenAnswer(invocation -> {
            RelayPolicyEntity entity = invocation.getArgument(0);
            policies.put(key(entity.getScopeType(), entity.getScopeId()), entity);
            return entity;
        });
        RelayProperties properties = new RelayProperties();
        properties.getQuota().setDefaultDailyTokenLimit(1_000);
        properties.getQuota().setDefaultRequestWindowLimit(0);
        service = new PolicyService(policyRepository, apiKeyRepository, userRepository, properties);

        ApiKeyEntity apiKey = new ApiKeyEntity();
        apiKey.setId("key-1");
        apiKey.setUserId("user-1");
        when(apiKeyRepository.findById("key-1")).thenReturn(Optional.of(apiKey));
        UserEntity user = new UserEntity();
        user.setId("user-1");
        user.setTenantId("tenant-a");
        when(userRepository.findById("user-1")).thenReturn(Optional.of(user));
    }

    @Test
    void resolvesDefaultTenantUserAndApiKeyLayersInOrder() {
        policies.put(key(PolicyScope.DEFAULT, "*"), policy(PolicyScope.DEFAULT, "*",
                900, null, null, null, true));
        policies.put(key(PolicyScope.TENANT, "tenant-a"), policy(PolicyScope.TENANT, "tenant-a",
                null, 5, null, null, true));
        policies.put(key(PolicyScope.USER, "user-1"), policy(PolicyScope.USER, "user-1",
                null, null, null, 3.0D, true));
        policies.put(key(PolicyScope.API_KEY, "key-1"), policy(PolicyScope.API_KEY, "key-1",
                50, null, 2, null, true));

        EffectivePolicy effective = service.resolveForApiKey("key-1");

        assertThat(effective.dailyTokenLimit()).isEqualTo(50);
        assertThat(effective.requestWindowLimit()).isEqualTo(5);
        assertThat(effective.schedulingPriorityLimit()).isEqualTo(2);
        assertThat(effective.schedulingWeight()).isEqualTo(3.0D);
    }

    @Test
    void ignoresDisabledPolicyAndUsesInheritedValue() {
        policies.put(key(PolicyScope.DEFAULT, "*"), policy(PolicyScope.DEFAULT, "*",
                800, 4, 1, 2.0D, true));
        policies.put(key(PolicyScope.API_KEY, "key-1"), policy(PolicyScope.API_KEY, "key-1",
                10, 1, 0, 0.5D, false));

        EffectivePolicy effective = service.resolveForApiKey("key-1");

        assertThat(effective).isEqualTo(new EffectivePolicy(800, 4, 1, 2.0D));
    }

    @Test
    void upsertInvalidatesCachedPolicyAndNullFieldsInherit() {
        EffectivePolicy initial = service.resolveForApiKey("key-1");
        assertThat(initial.dailyTokenLimit()).isEqualTo(1_000);

        service.upsert(PolicyScope.API_KEY, "key-1",
                new PolicySpec(25, null, 3, null, true));

        EffectivePolicy updated = service.resolveForApiKey("key-1");
        assertThat(updated.dailyTokenLimit()).isEqualTo(25);
        assertThat(updated.requestWindowLimit()).isZero();
        assertThat(updated.schedulingPriorityLimit()).isEqualTo(3);
        assertThat(updated.schedulingWeight()).isEqualTo(1.0D);
        assertThat(service.list()).hasSize(1);
    }

    @Test
    void updatesQuotaLimitsWithoutOverwritingSchedulingPolicy() {
        policies.put(key(PolicyScope.API_KEY, "key-1"), policy(PolicyScope.API_KEY, "key-1",
                100, 2, 3, 2.0D, true));

        RelayPolicyEntity updated = service.updateQuotaLimits("key-1", 500, 6);

        assertThat(updated.getDailyTokenLimit()).isEqualTo(500);
        assertThat(updated.getRequestWindowLimit()).isEqualTo(6);
        assertThat(updated.getSchedulingPriorityLimit()).isEqualTo(3);
        assertThat(updated.getSchedulingWeight()).isEqualTo(2.0D);
        assertThat(service.resolveForApiKey("key-1").dailyTokenLimit()).isEqualTo(500);
    }
    @Test
    void assignTenantMovesUserToAnotherPolicyScope() {
        policies.put(key(PolicyScope.TENANT, "tenant-a"), policy(PolicyScope.TENANT, "tenant-a",
                null, null, 2, null, true));
        policies.put(key(PolicyScope.TENANT, "tenant-b"), policy(PolicyScope.TENANT, "tenant-b",
                null, null, 7, null, true));
        UserEntity user = new UserEntity();
        user.setId("user-1");
        user.setTenantId("tenant-a");
        when(userRepository.findById("user-1")).thenReturn(Optional.of(user));
        when(userRepository.save(any(UserEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        assertThat(service.resolveForApiKey("key-1").schedulingPriorityLimit()).isEqualTo(2);

        service.assignTenant("user-1", "tenant-b");

        assertThat(service.resolveForApiKey("key-1").schedulingPriorityLimit()).isEqualTo(7);
    }

    private RelayPolicyEntity policy(PolicyScope scope, String scopeId, Integer daily,
                                     Integer request, Integer priority, Double weight, boolean enabled) {
        RelayPolicyEntity entity = new RelayPolicyEntity();
        entity.setId(scope.name() + ":" + scopeId);
        entity.setScopeType(scope);
        entity.setScopeId(scopeId);
        entity.setDailyTokenLimit(daily);
        entity.setRequestWindowLimit(request);
        entity.setSchedulingPriorityLimit(priority);
        entity.setSchedulingWeight(weight);
        entity.setEnabled(enabled);
        return entity;
    }

    private String key(PolicyScope scope, String scopeId) {
        return scope.name() + ":" + scopeId;
    }
}
package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.PolicyRequest;
import com.openrouter.relay.api.dto.PolicyResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.policy.PolicyScope;
import com.openrouter.relay.policy.PolicyService;
import com.openrouter.relay.policy.PolicySpec;
import com.openrouter.relay.policy.RelayPolicyEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminPolicyControllerTest {

    private final PolicyService policyService = mock(PolicyService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminPolicyController controller = new AdminPolicyController(policyService, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("relay.user")).thenReturn(user("USER"));

        assertThatThrownBy(() -> controller.list(request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminCanUpsertApiKeyPolicy() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("relay.user")).thenReturn(user("ADMIN"));
        RelayPolicyEntity entity = new RelayPolicyEntity();
        entity.setId("API_KEY:key-1");
        entity.setScopeType(PolicyScope.API_KEY);
        entity.setScopeId("key-1");
        entity.setDailyTokenLimit(50);
        entity.setRequestWindowLimit(2);
        entity.setSchedulingPriorityLimit(2);
        entity.setSchedulingWeight(2.5D);
        entity.setEnabled(true);
        entity.setCreatedAt(LocalDateTime.now());
        entity.setUpdatedAt(LocalDateTime.now());
        when(policyService.upsert(eq(PolicyScope.API_KEY), eq("key-1"), eq(
                new PolicySpec(50, 2, 2, 2.5D, true)))).thenReturn(entity);
        PolicyRequest body = new PolicyRequest();
        body.setDailyTokenLimit(50);
        body.setRequestWindowLimit(2);
        body.setSchedulingPriorityLimit(2);
        body.setSchedulingWeight(2.5D);
        body.setEnabled(true);

        PolicyResponse response = controller.upsert("API_KEY", "key-1", body, request);

        assertThat(response.getScopeType()).isEqualTo(PolicyScope.API_KEY);
        assertThat(response.getScopeId()).isEqualTo("key-1");
        assertThat(response.getDailyTokenLimit()).isEqualTo(50);
        verify(policyService).upsert(eq(PolicyScope.API_KEY), eq("key-1"), eq(
                new PolicySpec(50, 2, 2, 2.5D, true)));
        verify(auditService).record(eq(request), eq("policy.upsert"), eq("POLICY"),
                eq("API_KEY:key-1"), org.mockito.ArgumentMatchers.anyMap());
    }

    private UserEntity user(String role) {
        UserEntity user = new UserEntity();
        user.setId("u-1");
        user.setUsername("test");
        user.setRole(role);
        return user;
    }
}
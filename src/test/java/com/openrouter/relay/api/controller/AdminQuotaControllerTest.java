package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.AdminQuotaResponse;
import com.openrouter.relay.api.dto.QuotaAdjustmentRequest;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.policy.EffectivePolicy;
import com.openrouter.relay.quota.QuotaAdministrationService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminQuotaControllerTest {

    private final QuotaAdministrationService quotaService = mock(QuotaAdministrationService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminQuotaController controller = new AdminQuotaController(quotaService, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request(user("USER"));

        assertThatThrownBy(() -> controller.get("key-1", request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminAdjustsQuotaAndWritesAudit() {
        HttpServletRequest request = request(user("ADMIN"));
        QuotaAdministrationService.QuotaSnapshot snapshot = new QuotaAdministrationService.QuotaSnapshot(
                "key-1", new EffectivePolicy(500, 3, 1, 1.5D), 20, 1, List.of());
        when(quotaService.adjust("key-1", 500, 3, true)).thenReturn(snapshot);
        QuotaAdjustmentRequest body = new QuotaAdjustmentRequest();
        body.setDailyTokenLimit(500);
        body.setRequestWindowLimit(3);
        body.setResetToday(true);

        AdminQuotaResponse response = controller.adjust("key-1", body, request);

        assertThat(response.getDailyTokenLimit()).isEqualTo(500);
        assertThat(response.getRequestWindowLimit()).isEqualTo(3);
        assertThat(response.getTotalUsedTokens()).isEqualTo(20);
        verify(auditService).record(eq(request), eq("quota.adjust.reset"), eq("API_KEY"),
                eq("key-1"), anyMap());
    }

    private HttpServletRequest request(UserEntity user) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("relay.user")).thenReturn(user);
        return request;
    }

    private UserEntity user(String role) {
        UserEntity user = new UserEntity();
        user.setId("admin-1");
        user.setUsername("admin");
        user.setRole(role);
        return user;
    }
}
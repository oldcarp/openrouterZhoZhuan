package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.ApiKeyExpiryRequest;
import com.openrouter.relay.api.dto.ApiKeyRateLimitRequest;
import com.openrouter.relay.api.dto.ApiKeySummaryResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.auth.ApiKeyManagementService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminApiKeyControllerTest {

    private final ApiKeyManagementService service = mock(ApiKeyManagementService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminApiKeyController controller = new AdminApiKeyController(service, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request(user("USER"));

        assertThatThrownBy(() -> controller.list(null, 0, 20, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminRevokesKeyAndWritesAudit() {
        HttpServletRequest request = request(user("ADMIN"));
        ApiKeyEntity key = key("key-1", false);
        when(service.revoke("key-1")).thenReturn(key);

        ApiKeySummaryResponse response = controller.revoke("key-1", request);

        assertThat(response.isEnabled()).isFalse();
        verify(auditService).record(eq(request), eq("api_key.revoke"), eq("API_KEY"),
                eq("key-1"), anyMap());
    }

    @Test
    @SuppressWarnings("unchecked")
    void adminUpdatesExpiryAndRateLimit() {
        HttpServletRequest request = request(user("ADMIN"));
        ApiKeyEntity key = key("key-1", true);
        LocalDateTime expiry = LocalDateTime.now().plusDays(1);
        key.setExpiresAt(expiry);
        key.setRateLimitRpm(20);
        when(service.updateExpiry("key-1", expiry)).thenReturn(key);
        when(service.updateRateLimit("key-1", 20)).thenReturn(key);
        ApiKeyExpiryRequest expiryRequest = new ApiKeyExpiryRequest();
        expiryRequest.setExpiresAt(expiry);
        ApiKeyRateLimitRequest limitRequest = new ApiKeyRateLimitRequest();
        limitRequest.setRateLimitRpm(20);

        ApiKeySummaryResponse expiryResponse = controller.updateExpiry("key-1", expiryRequest, request);
        ApiKeySummaryResponse limitResponse = controller.updateRateLimit("key-1", limitRequest, request);

        assertThat(expiryResponse.getExpiresAt()).isEqualTo(expiry);
        assertThat(limitResponse.getRateLimitRpm()).isEqualTo(20);
        verify(auditService).record(eq(request), eq("api_key.expiry.update"), eq("API_KEY"),
                eq("key-1"), anyMap());
        verify(auditService).record(eq(request), eq("api_key.rate_limit.update"), eq("API_KEY"),
                eq("key-1"), anyMap());
    }

    private ApiKeyEntity key(String id, boolean enabled) {
        ApiKeyEntity key = new ApiKeyEntity();
        key.setId(id);
        key.setUserId("user-1");
        key.setEnabled(enabled);
        key.setRateLimitRpm(0);
        return key;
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
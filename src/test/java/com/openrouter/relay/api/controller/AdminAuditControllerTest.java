package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.ManagementAuditPageResponse;
import com.openrouter.relay.audit.ManagementAuditEntity;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminAuditControllerTest {

    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminAuditController controller = new AdminAuditController(auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request(user("USER"));

        assertThatThrownBy(() -> controller.list(null, null, null, 0, 20, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminListsAuditRecordsWithDetails() {
        HttpServletRequest request = request(user("ADMIN"));
        ManagementAuditEntity entity = new ManagementAuditEntity();
        entity.setId(1L);
        entity.setActorUserId("admin-1");
        entity.setAction("api_key.revoke");
        entity.setTargetType("API_KEY");
        entity.setTargetId("key-1");
        entity.setCreatedAt(LocalDateTime.now());
        when(auditService.search("admin-1", "api_key.revoke", "API_KEY", 0, 20))
                .thenReturn(new PageImpl<>(List.of(entity), PageRequest.of(0, 20), 1));
        when(auditService.details(entity)).thenReturn(Map.of("enabled", false));

        ManagementAuditPageResponse response = controller.list(
                "admin-1", "api_key.revoke", "API_KEY", 0, 20, request);

        assertThat(response.getTotalElements()).isEqualTo(1);
        assertThat(response.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getAction()).isEqualTo("api_key.revoke");
                    assertThat(item.getDetails()).containsEntry("enabled", false);
                });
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
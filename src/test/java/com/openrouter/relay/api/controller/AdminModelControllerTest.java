package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.ModelCooldownRequest;
import com.openrouter.relay.api.dto.ModelDowngradeRequest;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminModelControllerTest {

    private final ModelRegistry registry = mock(ModelRegistry.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminModelController controller = new AdminModelController(registry, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request(user("USER"));

        assertThatThrownBy(() -> controller.list(request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminDowngradesModelAndWritesAudit() {
        HttpServletRequest request = request(user("ADMIN"));
        ModelInfo current = model("model-a", "1", true);
        ModelInfo updated = model("model-a", "4", true);
        when(registry.find("model-a")).thenReturn(Optional.of(current));
        when(registry.updatePriority("model-a", 4)).thenReturn(Optional.of(updated));
        ModelDowngradeRequest body = new ModelDowngradeRequest();
        body.setDelta(3);

        ModelInfo result = controller.downgrade("model-a", body, request);

        assertThat(result.getPriority()).isEqualTo("4");
        verify(registry).updatePriority("model-a", 4);
        verify(auditService).record(eq(request), eq("model.priority.update"), eq("MODEL"),
                eq("model-a"), anyMap());
    }

    @Test
    void adminSetsAndClearsManualCooldown() {
        HttpServletRequest request = request(user("ADMIN"));
        ModelInfo normal = model("model-a", "1", true);
        ModelInfo cooling = model("model-a", "1", true);
        when(registry.find("model-a")).thenReturn(Optional.of(normal));
        ModelCooldownRequest cooldown = new ModelCooldownRequest();
        cooldown.setDurationSeconds(120L);

        controller.setCooldown("model-a", cooldown, request);
        controller.clearCooldown("model-a", request);

        verify(registry).updateRateLimit(eq("model-a"), org.mockito.ArgumentMatchers.any(LocalDateTime.class));
        verify(registry).clearRateLimit("model-a");
        verify(auditService).record(eq(request), eq("model.cooldown.set"), eq("MODEL"),
                eq("model-a"), anyMap());
        verify(auditService).record(eq(request), eq("model.cooldown.clear"), eq("MODEL"),
                eq("model-a"), anyMap());
    }

    private ModelInfo model(String id, String priority, boolean enabled) {
        return ModelInfo.builder().id(id).priority(priority).enabled(enabled).healthScore(100D).build();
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
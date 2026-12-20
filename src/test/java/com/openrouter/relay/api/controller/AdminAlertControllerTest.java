package com.openrouter.relay.api.controller;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.AlertEvaluator;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminAlertControllerTest {

    private final AlertEvaluator evaluator = mock(AlertEvaluator.class);
    private final AdminAlertController controller = new AdminAlertController(evaluator);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("relay.user")).thenReturn(user("USER"));

        assertThatThrownBy(() -> controller.list(request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    @SuppressWarnings("unchecked")
    void adminReceivesCurrentAlertStatuses() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("relay.user")).thenReturn(user("ADMIN"));
        AlertEvaluator.AlertStatus status = new AlertEvaluator.AlertStatus(
                "upstream_error_rate", true, 0.2D, 0.05D, 2.0D, 10.0D, 10L, 1234L);
        when(evaluator.statuses()).thenReturn(List.of(status));
        when(evaluator.lastEvaluatedAtEpochMilli()).thenReturn(1234L);

        Map<String, Object> response = controller.list(request);

        assertThat(response.get("last_evaluated_at")).isEqualTo(1234L);
        assertThat((List<AlertEvaluator.AlertStatus>) response.get("alerts")).containsExactly(status);
    }

    private UserEntity user(String role) {
        UserEntity user = new UserEntity();
        user.setId("u-1");
        user.setUsername("test");
        user.setRole(role);
        return user;
    }
}
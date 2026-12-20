package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.CapacityReportResponse;
import com.openrouter.relay.capacity.CapacityAdvisorService;
import com.openrouter.relay.capacity.CapacityReport;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminCapacityControllerTest {

    private final CapacityAdvisorService service = mock(CapacityAdvisorService.class);
    private final AdminCapacityController controller = new AdminCapacityController(service);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request("USER");

        assertThatThrownBy(() -> controller.report(7, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminReceivesCapacityRecommendationsAndModelBreakdown() {
        HttpServletRequest request = request("ADMIN");
        CapacityReport report = new CapacityReport(
                LocalDateTime.now(), 7, 100, 99, 1, 0, 0, 0,
                0.99D, 0.01D, 0.0D, 1_000.0D, 60_000, 20, 3_000.0D,
                4, 5, "capacity_headroom", 4.0D, 240.0D, 300.0D,
                10, 12, "increase_context_capacity", 1.0D, 1.0D, "stable",
                List.of(new CapacityReport.ModelCapacityProfile(
                        "model-a", 100, 99, 1, 0, 0, 0, 0.01D, 0.0D,
                        1_000.0D, 2_000, 0.1D, 60_000, 20, 3_000.0D)));
        when(service.report(7)).thenReturn(report);

        CapacityReportResponse response = controller.report(7, request);

        assertThat(response.getRecommendedConcurrency()).isEqualTo(5);
        assertThat(response.getConcurrencyRecommendationReason()).isEqualTo("capacity_headroom");
        assertThat(response.getRecommendedRecentMessages()).isEqualTo(12);
        assertThat(response.getModels()).singleElement().satisfies(model -> {
            assertThat(model.getModelId()).isEqualTo("model-a");
            assertThat(model.getTrafficScore()).isEqualTo(0.1D);
        });
    }

    private HttpServletRequest request(String role) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        UserEntity user = new UserEntity();
        user.setId("u-1");
        user.setUsername("test");
        user.setRole(role);
        when(request.getAttribute("relay.user")).thenReturn(user);
        return request;
    }
}
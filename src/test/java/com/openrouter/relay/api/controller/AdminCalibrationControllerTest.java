package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.CalibrationReportResponse;
import com.openrouter.relay.calibration.CalibrationRecommendation;
import com.openrouter.relay.calibration.CalibrationReport;
import com.openrouter.relay.calibration.ThresholdCalibrationService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.operations.OperationalEventSummary;
import com.openrouter.relay.operations.OperationalMetricsSummary;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminCalibrationControllerTest {

    private final ThresholdCalibrationService service = mock(ThresholdCalibrationService.class);
    private final AdminCalibrationController controller = new AdminCalibrationController(service);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request("USER");
        assertThatThrownBy(() -> controller.report(7, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminReceivesCalibrationReport() {
        HttpServletRequest request = request("ADMIN");
        CalibrationReport report = new CalibrationReport(
                LocalDateTime.now(), 7, 5,
                new OperationalMetricsSummary(7, 100, 1, 0, 50, 1, 100, 2, 5, 1, 0),
                new OperationalEventSummary(7, 2, 1, 0, 1, Map.of("inspection", 2L), Map.of("failed", 1L),
                        List.of(new OperationalEventSummary.TypeSummary("inspection", 2, 1, 0, 1)),
                        LocalDateTime.now().minusHours(2), LocalDateTime.now()),
                0, 7, 1_000, 50, List.of(),
                List.of(new CalibrationRecommendation("relay.alert.minimum-samples", "5", "7",
                        "samples", true, "high", "noise_filter", "dailySamples=100", "config_restart", "note")));
        when(service.report(7)).thenReturn(report);

        CalibrationReportResponse response = controller.report(7, request);

        assertThat(response.getOperationalMetrics().getEntryRequests()).isEqualTo(100);
        assertThat(response.getOperationalEvents().getFailed()).isEqualTo(1);
        assertThat(response.getRecommendations()).singleElement().satisfies(item -> {
            assertThat(item.getParameter()).isEqualTo("relay.alert.minimum-samples");
            assertThat(item.getRecommendedValue()).isEqualTo("7");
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
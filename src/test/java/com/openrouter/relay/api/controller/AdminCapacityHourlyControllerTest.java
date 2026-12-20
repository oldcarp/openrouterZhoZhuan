package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.CapacityHourlyResponse;
import com.openrouter.relay.capacity.CapacityHourlyReport;
import com.openrouter.relay.capacity.CapacityHourlyService;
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

class AdminCapacityHourlyControllerTest {

    private final CapacityHourlyService service = mock(CapacityHourlyService.class);
    private final AdminCapacityHourlyController controller = new AdminCapacityHourlyController(service);

    @Test
    void rejectsNonAdminUser() {
        assertThatThrownBy(() -> controller.report(7, 24, request("USER")))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminReceivesHourlyProfileAndForecast() {
        CapacityHourlyReport report = new CapacityHourlyReport(
                LocalDateTime.now(), 7, 24, "medium", 100, 98, 2, 1, 0, 0,
                0.98D, 0.02D, 0.01D, 120.0D, 18,
                LocalDateTime.now().minusHours(2), 20, 10,
                List.of(new CapacityHourlyReport.HourlyPoint(
                        LocalDateTime.now(), 5, 1.0D, 0.0D, 100.0D)),
                List.of(new CapacityHourlyReport.TimeOfDayProfile(
                        10, 7, 35, 5.0D, 1.0D, 1.0D, 0.0D, 100.0D)),
                List.of(new CapacityHourlyReport.HourlyForecast(
                        1, LocalDateTime.now().plusHours(1), 11, 7, 6, 3, 10, 2.0D, "high")),
                List.of("note"));
        when(service.report(7, 24)).thenReturn(report);

        CapacityHourlyResponse response = controller.report(7, 24, request("ADMIN"));

        assertThat(response.getPeakHourOfDay()).isEqualTo(10);
        assertThat(response.getTimeOfDayProfile()).singleElement()
                .satisfies(item -> assertThat(item.getAverageAttempts()).isEqualTo(5.0D));
        assertThat(response.getHourlyForecast()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getProjectedAttempts()).isEqualTo(6);
                    assertThat(item.getUpperAttempts()).isEqualTo(10);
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
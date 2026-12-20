package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.CapacityForecastResponse;
import com.openrouter.relay.capacity.CapacityForecastReport;
import com.openrouter.relay.capacity.CapacityForecastService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminCapacityForecastControllerTest {

    private final CapacityForecastService service = mock(CapacityForecastService.class);
    private final AdminCapacityForecastController controller = new AdminCapacityForecastController(service);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request("USER");
        assertThatThrownBy(() -> controller.forecast(14, 7, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminReceivesForecast() {
        HttpServletRequest request = request("ADMIN");
        CapacityForecastReport report = new CapacityForecastReport(
                LocalDateTime.now(), 14, 7, "medium", 280, 2_800, 20.0D, 200.0D,
                1.0D, 10.0D, 180, 1_900, 0.28D, 4, 5, 6, "scale_up_recommended",
                List.of(new CapacityForecastReport.ForecastDay(1, LocalDate.now().plusDays(1), 25, 250)),
                List.of(new CapacityForecastReport.ForecastBreakdown("text", "STANDARD", 280,
                        0.98D, 0.01D, 100.0D, 1.0D)),
                List.of("note"));
        when(service.report(14, 7)).thenReturn(report);

        CapacityForecastResponse response = controller.forecast(14, 7, request);

        assertThat(response.getProjectedConcurrency()).isEqualTo(6);
        assertThat(response.getConcurrencyRisk()).isEqualTo("scale_up_recommended");
        assertThat(response.getBreakdowns()).singleElement()
                .satisfies(item -> assertThat(item.getRequestType()).isEqualTo("STANDARD"));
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
package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.GovernanceTrendResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.capacity.CapacityForecastReport;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.governance.DataGovernanceExportService;
import com.openrouter.relay.governance.DataGovernanceTrendService;
import com.openrouter.relay.governance.GovernanceTrendReport;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminGovernanceAnalyticsControllerTest {

    private final DataGovernanceTrendService trendService = mock(DataGovernanceTrendService.class);
    private final DataGovernanceExportService exportService = mock(DataGovernanceExportService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminGovernanceAnalyticsController controller =
            new AdminGovernanceAnalyticsController(trendService, exportService, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request("USER");
        assertThatThrownBy(() -> controller.trends(7, 7, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminReceivesTrendReportAndStreamsExportWithAudit() throws Exception {
        HttpServletRequest request = request("ADMIN");
        GovernanceTrendReport report = new GovernanceTrendReport(
                LocalDateTime.now(), 7, LocalDate.now().minusDays(6), LocalDate.now(),
                List.of(), List.of(), List.of(), List.of(), forecast());
        when(trendService.report(7, 7)).thenReturn(report);
        GovernanceTrendResponse response = controller.trends(7, 7, request);
        assertThat(response.getDays()).isEqualTo(7);
        assertThat(response.getCapacityForecast().getProjectedConcurrency()).isEqualTo(5);

        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        when(exportService.export(eq("audit"), any(), any(), eq(5), eq("csv"), any()))
                .thenAnswer(invocation -> {
                    java.io.OutputStream output = invocation.getArgument(5);
                    output.write("data".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    return 3L;
                });
        controller.export("audit", LocalDate.now().minusDays(1).toString(), LocalDate.now().toString(),
                5, "csv", request, servletResponse);

        assertThat(servletResponse.getContentType()).startsWith("text/csv");
        assertThat(servletResponse.getHeader("Content-Disposition")).contains("governance-audit-").endsWith(".csv\"");
        assertThat(servletResponse.getContentAsByteArray()).hasSize(4);
        verify(auditService).record(eq(request), eq("governance.export"), eq("GOVERNANCE_EXPORT"),
                eq("audit"), anyMap());
    }

    @Test
    void rejectsInvalidDate() {
        HttpServletRequest request = request("ADMIN");
        assertThatThrownBy(() -> controller.export("audit", "bad-date", null, 10, "csv",
                request, new MockHttpServletResponse()))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(400));
    }

    private CapacityForecastReport forecast() {
        return new CapacityForecastReport(LocalDateTime.now(), 7, 7, "medium", 10, 100,
                2.0D, 20.0D, 0.0D, 0.0D, 14, 140, 0.0D, 4, 4, 5, "scale_up_recommended",
                List.of(), List.of(), List.of());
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
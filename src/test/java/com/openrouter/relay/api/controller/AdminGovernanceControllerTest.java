package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.GovernanceCleanupResponse;
import com.openrouter.relay.api.dto.GovernanceReportResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.governance.DataGovernanceService;
import com.openrouter.relay.governance.GovernanceCleanupResult;
import com.openrouter.relay.governance.GovernanceReport;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminGovernanceControllerTest {

    private final DataGovernanceService service = mock(DataGovernanceService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminGovernanceController controller = new AdminGovernanceController(service, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request("USER");

        assertThatThrownBy(() -> controller.report(request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminReceivesReportAndActualCleanupIsAudited() {
        HttpServletRequest request = request("ADMIN");
        GovernanceReport report = new GovernanceReport(
                LocalDateTime.now(), List.of(new GovernanceReport.DatasetSnapshot(
                        "audit", "management_audit", 365, 10, 2, "2025-01-01T00:00",
                        "2025-01-01T00:00", "2026-01-01T00:00", "active")),
                Map.of("model.disable", 5L), Map.of("rate_limit", 2L), Map.of("success", 2L),
                List.of(new GovernanceReport.TrafficModelSummary("model-a", 10, 9, 1, 1, 1_000, 100.0D)),
                3, 60, 6, 2, 8, "2026-01-01T00:00", "2026-02-01T00:00", Map.of("model-a", 2L));
        when(service.report()).thenReturn(report);
        GovernanceReportResponse response = controller.report(request);
        assertThat(response.getDatasets()).singleElement()
                .satisfies(dataset -> assertThat(dataset.getTableName()).isEqualTo("management_audit"));
        assertThat(response.getTrafficByModel()).singleElement()
                .satisfies(model -> assertThat(model.getModelId()).isEqualTo("model-a"));

        GovernanceCleanupResult cleanup = new GovernanceCleanupResult(
                LocalDateTime.now(), LocalDateTime.now(), false,
                List.of(new GovernanceCleanupResult.DatasetCleanup(
                        "audit", "management_audit", 365, "2025-01-01T00:00",
                        2, 2, 1, false, "completed")));
        when(service.cleanup(false)).thenReturn(cleanup);
        GovernanceCleanupResponse cleanupResponse = controller.cleanup(false, request);
        assertThat(cleanupResponse.getDatasets()).singleElement()
                .satisfies(dataset -> assertThat(dataset.getDeletedRows()).isEqualTo(2));
        verify(auditService).record(eq(request), eq("governance.cleanup"), eq("DATA_GOVERNANCE"),
                eq("retention"), anyMap());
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
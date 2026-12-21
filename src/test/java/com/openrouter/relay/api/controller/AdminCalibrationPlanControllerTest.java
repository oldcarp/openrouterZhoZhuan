package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.CalibrationExperimentPlanRequest;
import com.openrouter.relay.api.dto.CalibrationExperimentPlanResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.calibration.CalibrationExperimentPlanReport;
import com.openrouter.relay.calibration.CalibrationExperimentPlanService;
import com.openrouter.relay.calibration.CalibrationExperimentPlanSpec;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminCalibrationPlanControllerTest {

    private final CalibrationExperimentPlanService planService = mock(CalibrationExperimentPlanService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminCalibrationPlanController controller =
            new AdminCalibrationPlanController(planService, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request("USER");
        assertThatThrownBy(() -> controller.list(20, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void createsPlanWithScheduleAndStopConditionsAndAudits() {
        HttpServletRequest request = request("ADMIN");
        LocalDateTime scheduledAt = LocalDateTime.now().plusHours(2);
        CalibrationExperimentPlanReport report = report("plan-1", "PENDING", scheduledAt);
        when(planService.create(any(CalibrationExperimentPlanSpec.class), eq("u-1"))).thenReturn(report);
        CalibrationExperimentPlanRequest body = new CalibrationExperimentPlanRequest();
        body.setMode("CANARY");
        body.setParameter("scheduling.traffic_performance.weight");
        body.setCandidateValue(1.5D);
        body.setCanaryPercent(10);
        body.setDurationMinutes(60);
        body.setMinSamples(100);
        body.setStopWhenMinSamplesReached(true);
        body.setStopOnActiveAlert(false);
        body.setMaxAbsoluteFailureRate(0.15D);
        body.setScheduledAt(scheduledAt);

        CalibrationExperimentPlanResponse response = controller.create(body, request);

        ArgumentCaptor<CalibrationExperimentPlanSpec> spec =
                ArgumentCaptor.forClass(CalibrationExperimentPlanSpec.class);
        verify(planService).create(spec.capture(), eq("u-1"));
        assertThat(spec.getValue().scheduledAt()).isEqualTo(scheduledAt);
        assertThat(spec.getValue().stopWhenMinSamplesReached()).isTrue();
        assertThat(spec.getValue().stopOnActiveAlert()).isFalse();
        assertThat(spec.getValue().maxAbsoluteFailureRate()).isEqualTo(0.15D);
        assertThat(response.getId()).isEqualTo("plan-1");
        verify(auditService).record(eq(request), eq("calibration_plan.create"),
                eq("CALIBRATION_PLAN"), eq("plan-1"), anyMap());
    }

    @Test
    void runsAndCancelsPlanWithAudit() {
        HttpServletRequest request = request("ADMIN");
        CalibrationExperimentPlanReport running = report("plan-1", "RUNNING", LocalDateTime.now());
        when(planService.runNow("plan-1")).thenReturn(running);
        CalibrationExperimentPlanReport cancelled = report("plan-1", "CANCELLED", LocalDateTime.now());
        when(planService.cancel("plan-1")).thenReturn(cancelled);

        assertThat(controller.run("plan-1", request).getStatus()).isEqualTo("RUNNING");
        assertThat(controller.cancel("plan-1", request).getStatus()).isEqualTo("CANCELLED");

        verify(auditService).record(eq(request), eq("calibration_plan.run"),
                eq("CALIBRATION_PLAN"), eq("plan-1"), anyMap());
        verify(auditService).record(eq(request), eq("calibration_plan.cancel"),
                eq("CALIBRATION_PLAN"), eq("plan-1"), anyMap());
    }

    private CalibrationExperimentPlanReport report(String id, String status, LocalDateTime scheduledAt) {
        LocalDateTime now = LocalDateTime.now();
        return new CalibrationExperimentPlanReport(id, "CANARY",
                "scheduling.traffic_performance.weight", "1.5000", 10, 60, 100, "notes",
                false, true, null, null, 0.15D, null, null, scheduledAt, true, status,
                "RUNNING".equals(status) ? "exp-1" : null, null, "u-1", now, now, null, now, null);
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

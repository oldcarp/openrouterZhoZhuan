package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.CalibrationExperimentRequest;
import com.openrouter.relay.api.dto.CalibrationExperimentResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.calibration.CalibrationExperimentEvaluation;
import com.openrouter.relay.calibration.CalibrationExperimentMetrics;
import com.openrouter.relay.calibration.CalibrationExperimentReport;
import com.openrouter.relay.calibration.CalibrationExperimentService;
import com.openrouter.relay.calibration.CalibrationExperimentSpec;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminCalibrationExperimentControllerTest {

    private final CalibrationExperimentService service = mock(CalibrationExperimentService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminCalibrationExperimentController controller =
            new AdminCalibrationExperimentController(service, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request("USER");
        assertThatThrownBy(() -> controller.list(50, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminStartsExperimentAndRecordsAudit() {
        HttpServletRequest request = request("ADMIN");
        CalibrationExperimentReport report = report("exp-1", "RUNNING", null);
        when(service.start(any(CalibrationExperimentSpec.class), eq("u-1"))).thenReturn(report);
        CalibrationExperimentRequest body = new CalibrationExperimentRequest();
        body.setMode("CANARY");
        body.setParameter("scheduling.traffic_performance.weight");
        body.setCandidateValue(1.5D);
        body.setCanaryPercent(10);
        body.setDurationMinutes(60);
        body.setMinSamples(100);

        CalibrationExperimentResponse response = controller.start(body, request);

        ArgumentCaptor<CalibrationExperimentSpec> spec = ArgumentCaptor.forClass(CalibrationExperimentSpec.class);
        verify(service).start(spec.capture(), eq("u-1"));
        assertThat(spec.getValue().mode()).isEqualTo("CANARY");
        assertThat(spec.getValue().candidateValue()).isEqualTo(1.5D);
        assertThat(response.getId()).isEqualTo("exp-1");
        assertThat(response.getMetrics().getControl().getVariant()).isEqualTo("CONTROL");
        verify(auditService).record(eq(request), eq("calibration_experiment.start"),
                eq("CALIBRATION_EXPERIMENT"), eq("exp-1"), anyMap());
    }

    @Test
    void evaluatesAndAuditsOnlyStateTransitions() {
        HttpServletRequest request = request("ADMIN");
        CalibrationExperimentReport report = report("exp-1", "COMPLETED", "candidate_eligible_for_review");
        when(service.evaluate("exp-1")).thenReturn(
                new CalibrationExperimentEvaluation(report, true, "complete"));

        CalibrationExperimentResponse response = controller.evaluate("exp-1", request);

        assertThat(response.getStatus()).isEqualTo("COMPLETED");
        verify(auditService).record(eq(request), eq("calibration_experiment.evaluate_transition"),
                eq("CALIBRATION_EXPERIMENT"), eq("exp-1"), anyMap());

        when(service.evaluate("exp-2")).thenReturn(new CalibrationExperimentEvaluation(report, false, null));
        controller.evaluate("exp-2", request);
        verify(auditService, never()).record(eq(request), eq("calibration_experiment.evaluate_transition"),
                eq("CALIBRATION_EXPERIMENT"), eq("exp-2"), anyMap());
    }

    private CalibrationExperimentReport report(String id, String status, String outcome) {
        LocalDateTime now = LocalDateTime.now();
        return new CalibrationExperimentReport(id, "CANARY", "scheduling.traffic_performance.weight",
                "traffic_performance", "1.0000", "1.5000", 10, 60, 100, status, outcome,
                "test", "RUNNING".equals(status), "u-1", "", now, now, now.plusHours(1),
                "RUNNING".equals(status) ? null : now, null,
                new CalibrationExperimentMetrics(null, null, null),
                new CalibrationExperimentReport.Guardrails(5, 0.05D, 0.03D, 0.2D, 0.1D, 1.5D));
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
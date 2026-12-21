package com.openrouter.relay.calibration;

import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.config.RelayProperties;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CalibrationExperimentSchedulerTest {

    private final CalibrationExperimentService service = mock(CalibrationExperimentService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final RelayProperties properties = new RelayProperties();
    private final CalibrationExperimentScheduler scheduler =
            new CalibrationExperimentScheduler(service, properties, null, auditService);

    @Test
    void auditsAutomaticRollbackTransition() {
        CalibrationExperimentReport report = new CalibrationExperimentReport(
                "exp-1", "CANARY", "scheduling.traffic_performance.weight", "traffic_performance",
                "1.0000", "1.5000", 10, 60, 100, "ROLLED_BACK", "guardrail_breach",
                "treatment_failure_rate_guardrail", false, "u-1", "", LocalDateTime.now(),
                LocalDateTime.now(), LocalDateTime.now().plusHours(1), LocalDateTime.now(), null,
                new CalibrationExperimentMetrics(null, null, null),
                new CalibrationExperimentReport.Guardrails(5, 0.05D, 0.03D, 0.2D, 0.1D, 1.5D));
        when(service.evaluateRunning()).thenReturn(Optional.of(
                new CalibrationExperimentEvaluation(report, true, "rollback")));

        scheduler.scheduledEvaluate();

        verify(auditService).record(isNull(), eq("calibration_experiment.auto_rollback"),
                eq("CALIBRATION_EXPERIMENT"), eq("exp-1"), any());
    }

    @Test
    void startsDuePlansAndAuditsOnlyStartedOrFailedOutcomes() {
        CalibrationExperimentPlanService planService = mock(CalibrationExperimentPlanService.class);
        CalibrationExperimentScheduler planScheduler =
                new CalibrationExperimentScheduler(service, properties, null, auditService, planService);
        when(service.evaluateRunning()).thenReturn(Optional.empty());
        when(planService.runDue()).thenReturn(List.of(
                new CalibrationExperimentPlanService.PlanRunResult(
                        "plan-1", "STARTED", "exp-2", "RUNNING", null),
                new CalibrationExperimentPlanService.PlanRunResult(
                        "plan-2", "DEFERRED", null, "PENDING", "已有运行中的校准实验"),
                new CalibrationExperimentPlanService.PlanRunResult(
                        "plan-3", "FAILED", null, "FAILED", "目标调度规则已停用")));

        planScheduler.scheduledEvaluate();

        verify(planService).syncRunningPlans();
        verify(auditService).record(isNull(), eq("calibration_plan.auto_start"),
                eq("CALIBRATION_PLAN"), eq("plan-1"), any());
        verify(auditService).record(isNull(), eq("calibration_plan.auto_start_failed"),
                eq("CALIBRATION_PLAN"), eq("plan-3"), any());
        verify(auditService, org.mockito.Mockito.never()).record(isNull(),
                eq("calibration_plan.auto_start"), eq("CALIBRATION_PLAN"), eq("plan-2"), any());
    }
}
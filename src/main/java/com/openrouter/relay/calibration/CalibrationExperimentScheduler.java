package com.openrouter.relay.calibration;

import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.coordination.DistributedJobGuard;
import com.openrouter.relay.coordination.LeaseLockManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Component
public class CalibrationExperimentScheduler {

    private static final String JOB_NAME = "calibration-experiment-evaluation";

    private final CalibrationExperimentService experimentService;
    private final RelayProperties properties;
    private final DistributedJobGuard jobGuard;
    private final ManagementAuditService auditService;
    private final CalibrationExperimentPlanService planService;

    public CalibrationExperimentScheduler(CalibrationExperimentService experimentService,
                                          RelayProperties properties,
                                          DistributedJobGuard jobGuard,
                                          ManagementAuditService auditService) {
        this(experimentService, properties, jobGuard, auditService, null);
    }

    @Autowired
    public CalibrationExperimentScheduler(CalibrationExperimentService experimentService,
                                          RelayProperties properties,
                                          DistributedJobGuard jobGuard,
                                          ManagementAuditService auditService,
                                          CalibrationExperimentPlanService planService) {
        this.experimentService = experimentService;
        this.properties = properties;
        this.jobGuard = jobGuard;
        this.auditService = auditService;
        this.planService = planService;
    }

    @Scheduled(fixedDelayString = "${relay.calibration.experiment.evaluation-interval-millis:60000}",
            initialDelayString = "${relay.calibration.experiment.initial-delay-millis:30000}")
    public void scheduledEvaluate() {
        if (!properties.getCalibration().getExperiment().isEnabled()) {
            return;
        }
        try {
            Optional<LeaseLockManager.Lease> lease = jobGuard == null
                    ? Optional.empty() : jobGuard.tryAcquire(JOB_NAME);
            if (jobGuard != null && lease.isEmpty()) {
                log.debug("其他实例正在评估校准实验或启动计划，本实例跳过");
                return;
            }
            if (lease.isPresent()) {
                try (LeaseLockManager.Lease ignored = lease.get()) {
                    runEvaluation();
                }
            } else {
                runEvaluation();
            }
        } catch (RuntimeException exception) {
            log.warn("校准实验定时评估失败", exception);
        }
    }

    private void runEvaluation() {
        experimentService.evaluateRunning().ifPresent(this::auditTransition);
        if (planService == null) {
            return;
        }
        planService.syncRunningPlans();
        for (CalibrationExperimentPlanService.PlanRunResult result : planService.runDue()) {
            auditPlanRun(result);
        }
    }

    private void auditTransition(CalibrationExperimentEvaluation evaluation) {
        if (!evaluation.changed() || evaluation.report() == null) {
            return;
        }
        CalibrationExperimentReport report = evaluation.report();
        String action = switch (evaluation.transitionAction() == null ? "" : evaluation.transitionAction()) {
            case "rollback" -> "calibration_experiment.auto_rollback";
            case "complete" -> "calibration_experiment.auto_complete";
            case "rule_drift_detected" -> "calibration_experiment.auto_drift_detected";
            default -> "calibration_experiment.auto_transition";
        };
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("mode", report.mode());
        details.put("parameter", report.parameter());
        details.put("status", report.status());
        details.put("outcome", report.outcome());
        details.put("decisionReason", report.decisionReason());
        details.put("canaryPercent", report.canaryPercent());
        details.put("controlAttempts", report.metrics().control().attempts());
        details.put("treatmentAttempts", report.metrics().treatment().attempts());
        details.put("observationAttempts", report.metrics().observation().attempts());
        details.put("planId", report.planId());
        try {
            auditService.record(null, action, "CALIBRATION_EXPERIMENT", report.id(), details);
        } catch (RuntimeException exception) {
            log.warn("记录校准实验自动转换审计失败, experiment={}", report.id(), exception);
        }
    }

    private void auditPlanRun(CalibrationExperimentPlanService.PlanRunResult result) {
        if (result == null || "DEFERRED".equals(result.action())) {
            return;
        }
        String action = "STARTED".equals(result.action())
                ? "calibration_plan.auto_start" : "calibration_plan.auto_start_failed";
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("action", result.action());
        details.put("status", result.status());
        details.put("experimentId", result.experimentId());
        details.put("error", result.error());
        try {
            auditService.record(null, action, "CALIBRATION_PLAN", result.planId(), details);
        } catch (RuntimeException exception) {
            log.warn("记录校准实验计划自动启动审计失败, plan={}", result.planId(), exception);
        }
    }
}
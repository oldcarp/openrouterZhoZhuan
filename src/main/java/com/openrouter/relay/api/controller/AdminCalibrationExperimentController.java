package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.CalibrationExperimentRequest;
import com.openrouter.relay.api.dto.CalibrationExperimentResponse;
import com.openrouter.relay.api.dto.CalibrationExperimentStopRequest;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.calibration.CalibrationExperimentEvaluation;
import com.openrouter.relay.calibration.CalibrationExperimentReport;
import com.openrouter.relay.calibration.CalibrationExperimentService;
import com.openrouter.relay.calibration.CalibrationExperimentSpec;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/calibration/experiments")
@RequiredArgsConstructor
public class AdminCalibrationExperimentController {

    private final CalibrationExperimentService experimentService;
    private final ManagementAuditService auditService;

    @GetMapping
    public List<CalibrationExperimentResponse> list(@RequestParam(required = false) Integer limit,
                                                    HttpServletRequest request) {
        requireAdmin(request);
        return experimentService.list(limit).stream()
                .map(CalibrationExperimentResponse::from)
                .toList();
    }

    @PostMapping
    public CalibrationExperimentResponse start(@RequestBody CalibrationExperimentRequest body,
                                               HttpServletRequest request) {
        UserEntity admin = requireAdmin(request);
        CalibrationExperimentSpec spec = body == null ? null : new CalibrationExperimentSpec(
                body.getMode(), body.getParameter(), body.getCandidateValue(), body.getCanaryPercent(),
                body.getDurationMinutes(), body.getMinSamples(), body.getNotes(),
                body.getStopWhenMinSamplesReached(), body.getStopOnActiveAlert(),
                body.getMaxFailureRateIncrease(), body.getMaxRateLimitRateIncrease(),
                body.getMaxAbsoluteFailureRate(), body.getMaxAbsoluteRateLimitRate(),
                body.getMaxLatencyIncreaseRatio());
        CalibrationExperimentReport report = experimentService.start(spec, admin.getId());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("mode", report.mode());
        details.put("parameter", report.parameter());
        details.put("baselineValue", report.baselineValue());
        details.put("candidateValue", report.candidateValue());
        details.put("canaryPercent", report.canaryPercent());
        details.put("durationMinutes", report.durationMinutes());
        details.put("minSamples", report.minSamples());
        details.put("stopWhenMinSamplesReached", report.stopWhenMinSamplesReached());
        details.put("stopOnActiveAlert", report.stopOnActiveAlert());
        details.put("maxFailureRateIncrease", report.guardrails().maxFailureRateIncrease());
        details.put("maxRateLimitRateIncrease", report.guardrails().maxRateLimitRateIncrease());
        details.put("maxAbsoluteFailureRate", report.guardrails().maxAbsoluteFailureRate());
        details.put("maxAbsoluteRateLimitRate", report.guardrails().maxAbsoluteRateLimitRate());
        details.put("maxLatencyIncreaseRatio", report.guardrails().maxLatencyIncreaseRatio());
        auditService.record(request, "calibration_experiment.start", "CALIBRATION_EXPERIMENT",
                report.id(), details);
        return CalibrationExperimentResponse.from(report);
    }

    @GetMapping("/{id}")
    public CalibrationExperimentResponse get(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        return CalibrationExperimentResponse.from(experimentService.get(id));
    }

    @PostMapping("/{id}/evaluate")
    public CalibrationExperimentResponse evaluate(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        CalibrationExperimentEvaluation evaluation = experimentService.evaluate(id);
        if (evaluation.changed()) {
            auditService.record(request, "calibration_experiment.evaluate_transition",
                    "CALIBRATION_EXPERIMENT", evaluation.report().id(), transitionDetails(evaluation));
        }
        return CalibrationExperimentResponse.from(evaluation.report());
    }

    @PostMapping("/{id}/stop")
    public CalibrationExperimentResponse stop(@PathVariable String id,
                                              @RequestBody(required = false) CalibrationExperimentStopRequest body,
                                              HttpServletRequest request) {
        requireAdmin(request);
        String reason = body == null ? null : body.getReason();
        CalibrationExperimentReport report = experimentService.stop(id, reason);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("status", report.status());
        details.put("outcome", report.outcome());
        details.put("decisionReason", report.decisionReason());
        auditService.record(request, "calibration_experiment.stop", "CALIBRATION_EXPERIMENT",
                report.id(), details);
        return CalibrationExperimentResponse.from(report);
    }

    @PostMapping("/{id}/promote")
    public CalibrationExperimentResponse promote(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        CalibrationExperimentReport report = experimentService.promote(id);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("targetRule", report.targetRule());
        details.put("candidateValue", report.candidateValue());
        details.put("outcome", report.outcome());
        auditService.record(request, "calibration_experiment.promote", "CALIBRATION_EXPERIMENT",
                report.id(), details);
        return CalibrationExperimentResponse.from(report);
    }

    private Map<String, Object> transitionDetails(CalibrationExperimentEvaluation evaluation) {
        CalibrationExperimentReport report = evaluation.report();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("transitionAction", evaluation.transitionAction());
        details.put("status", report.status());
        details.put("outcome", report.outcome());
        details.put("decisionReason", report.decisionReason());
        return details;
    }

    private UserEntity requireAdmin(HttpServletRequest request) {
        Object attribute = request.getAttribute("relay.user");
        if (!(attribute instanceof UserEntity user)) {
            throw ApiException.unauthorized("未认证用户");
        }
        if (!"ADMIN".equalsIgnoreCase(user.getRole())) {
            throw ApiException.forbidden("需要管理员权限");
        }
        return user;
    }
}
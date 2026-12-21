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
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/calibration/plans")
@RequiredArgsConstructor
public class AdminCalibrationPlanController {

    private final CalibrationExperimentPlanService planService;
    private final ManagementAuditService auditService;

    @GetMapping
    public List<CalibrationExperimentPlanResponse> list(@RequestParam(required = false) Integer limit,
                                                        HttpServletRequest request) {
        requireAdmin(request);
        return planService.list(limit).stream().map(CalibrationExperimentPlanResponse::from).toList();
    }

    @GetMapping("/{id}")
    public CalibrationExperimentPlanResponse get(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        return CalibrationExperimentPlanResponse.from(planService.get(id));
    }

    @PostMapping
    public CalibrationExperimentPlanResponse create(@RequestBody CalibrationExperimentPlanRequest body,
                                                    HttpServletRequest request) {
        UserEntity admin = requireAdmin(request);
        CalibrationExperimentPlanReport report = planService.create(toSpec(body), admin.getId());
        auditService.record(request, "calibration_plan.create", "CALIBRATION_PLAN",
                report.id(), auditDetails(report));
        return CalibrationExperimentPlanResponse.from(report);
    }

    @PutMapping("/{id}")
    public CalibrationExperimentPlanResponse update(@PathVariable String id,
                                                    @RequestBody CalibrationExperimentPlanRequest body,
                                                    HttpServletRequest request) {
        requireAdmin(request);
        CalibrationExperimentPlanReport report = planService.update(id, toSpec(body));
        auditService.record(request, "calibration_plan.update", "CALIBRATION_PLAN",
                report.id(), auditDetails(report));
        return CalibrationExperimentPlanResponse.from(report);
    }

    @PostMapping("/{id}/cancel")
    public CalibrationExperimentPlanResponse cancel(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        CalibrationExperimentPlanReport report = planService.cancel(id);
        auditService.record(request, "calibration_plan.cancel", "CALIBRATION_PLAN",
                report.id(), auditDetails(report));
        return CalibrationExperimentPlanResponse.from(report);
    }

    @PostMapping("/{id}/run")
    public CalibrationExperimentPlanResponse run(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        CalibrationExperimentPlanReport report = planService.runNow(id);
        auditService.record(request, "calibration_plan.run", "CALIBRATION_PLAN",
                report.id(), auditDetails(report));
        return CalibrationExperimentPlanResponse.from(report);
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        planService.delete(id);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("deleted", true);
        auditService.record(request, "calibration_plan.delete", "CALIBRATION_PLAN", id, details);
    }

    private CalibrationExperimentPlanSpec toSpec(CalibrationExperimentPlanRequest body) {
        if (body == null) {
            return null;
        }
        return new CalibrationExperimentPlanSpec(
                body.getMode(), body.getParameter(), body.getCandidateValue(), body.getCanaryPercent(),
                body.getDurationMinutes(), body.getMinSamples(), body.getNotes(),
                body.getStopWhenMinSamplesReached(), body.getStopOnActiveAlert(),
                body.getMaxFailureRateIncrease(), body.getMaxRateLimitRateIncrease(),
                body.getMaxAbsoluteFailureRate(), body.getMaxAbsoluteRateLimitRate(),
                body.getMaxLatencyIncreaseRatio(), body.getScheduledAt());
    }

    private Map<String, Object> auditDetails(CalibrationExperimentPlanReport report) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("mode", report.mode());
        details.put("parameter", report.parameter());
        details.put("candidateValue", report.candidateValue());
        details.put("canaryPercent", report.canaryPercent());
        details.put("durationMinutes", report.durationMinutes());
        details.put("minSamples", report.minSamples());
        details.put("stopWhenMinSamplesReached", report.stopWhenMinSamplesReached());
        details.put("stopOnActiveAlert", report.stopOnActiveAlert());
        details.put("maxFailureRateIncrease", report.maxFailureRateIncrease());
        details.put("maxRateLimitRateIncrease", report.maxRateLimitRateIncrease());
        details.put("maxAbsoluteFailureRate", report.maxAbsoluteFailureRate());
        details.put("maxAbsoluteRateLimitRate", report.maxAbsoluteRateLimitRate());
        details.put("maxLatencyIncreaseRatio", report.maxLatencyIncreaseRatio());
        details.put("scheduledAt", report.scheduledAt());
        details.put("status", report.status());
        details.put("experimentId", report.experimentId());
        details.put("lastError", report.lastError());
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
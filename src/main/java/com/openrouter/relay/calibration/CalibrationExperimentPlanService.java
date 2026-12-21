package com.openrouter.relay.calibration;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.RelayMetrics;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static com.openrouter.relay.calibration.CalibrationExperimentConstants.ACTIVE_SLOT;
import static com.openrouter.relay.calibration.CalibrationExperimentConstants.STATUS_CANCELLED;
import static com.openrouter.relay.calibration.CalibrationExperimentConstants.STATUS_COMPLETED;
import static com.openrouter.relay.calibration.CalibrationExperimentConstants.STATUS_FAILED;
import static com.openrouter.relay.calibration.CalibrationExperimentConstants.STATUS_PENDING;
import static com.openrouter.relay.calibration.CalibrationExperimentConstants.STATUS_PROMOTED;
import static com.openrouter.relay.calibration.CalibrationExperimentConstants.STATUS_ROLLED_BACK;
import static com.openrouter.relay.calibration.CalibrationExperimentConstants.STATUS_RUNNING;

@Service
public class CalibrationExperimentPlanService {

    private static final int MAX_LIST_SIZE = 100;
    private static final int MAX_ERROR_LENGTH = 512;

    private final CalibrationExperimentPlanRepository repository;
    private final CalibrationExperimentRepository experimentRepository;
    private final CalibrationExperimentService experimentService;
    private final RelayProperties properties;
    private final RelayMetrics metrics;
    private final Clock clock;

    @Autowired
    public CalibrationExperimentPlanService(CalibrationExperimentPlanRepository repository,
                                             CalibrationExperimentRepository experimentRepository,
                                             CalibrationExperimentService experimentService,
                                             RelayProperties properties,
                                             RelayMetrics metrics) {
        this(repository, experimentRepository, experimentService, properties, metrics,
                Clock.systemDefaultZone());
    }

    CalibrationExperimentPlanService(CalibrationExperimentPlanRepository repository,
                                      CalibrationExperimentRepository experimentRepository,
                                      CalibrationExperimentService experimentService,
                                      RelayProperties properties,
                                      RelayMetrics metrics, Clock clock) {
        this.repository = repository;
        this.experimentRepository = experimentRepository;
        this.experimentService = experimentService;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    @Transactional
    public CalibrationExperimentPlanReport create(CalibrationExperimentPlanSpec spec, String createdBy) {
        CalibrationExperimentSpec normalized = experimentService.normalizeSpec(toExperimentSpec(spec));
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime scheduledAt = validateScheduledAt(spec == null ? null : spec.scheduledAt(), now);
        CalibrationExperimentPlanEntity entity = new CalibrationExperimentPlanEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setStatus(STATUS_PENDING);
        entity.setEnabled(true);
        entity.setCreatedBy(truncate(createdBy, 64));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        apply(entity, normalized, scheduledAt);
        CalibrationExperimentPlanEntity saved = repository.saveAndFlush(entity);
        recordMetric("create", saved.getStatus());
        return report(saved);
    }

    @Transactional
    public CalibrationExperimentPlanReport update(String id, CalibrationExperimentPlanSpec spec) {
        CalibrationExperimentPlanEntity entity = requirePlan(id);
        if (!STATUS_PENDING.equals(entity.getStatus()) || !entity.isEnabled()) {
            throw ApiException.conflict("仅待运行计划可修改");
        }
        CalibrationExperimentSpec normalized = experimentService.normalizeSpec(toExperimentSpec(spec));
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime scheduledAt = validateScheduledAt(spec == null ? null : spec.scheduledAt(), now);
        apply(entity, normalized, scheduledAt);
        entity.setUpdatedAt(now);
        CalibrationExperimentPlanEntity saved = repository.save(entity);
        recordMetric("update", saved.getStatus());
        return report(saved);
    }

    @Transactional
    public CalibrationExperimentPlanReport cancel(String id) {
        CalibrationExperimentPlanEntity entity = requirePlan(id);
        if (!STATUS_PENDING.equals(entity.getStatus())) {
            throw ApiException.conflict("仅待运行计划可取消");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        entity.setStatus(STATUS_CANCELLED);
        entity.setEnabled(false);
        entity.setEndedAt(now);
        entity.setUpdatedAt(now);
        CalibrationExperimentPlanEntity saved = repository.save(entity);
        recordMetric("cancel", saved.getStatus());
        return report(saved);
    }

    @Transactional
    public void delete(String id) {
        CalibrationExperimentPlanEntity entity = requirePlan(id);
        if (STATUS_RUNNING.equals(entity.getStatus())
                || STATUS_COMPLETED.equals(entity.getStatus())
                || STATUS_ROLLED_BACK.equals(entity.getStatus())
                || STATUS_PROMOTED.equals(entity.getStatus())) {
            throw ApiException.conflict("运行中或已产生实验结果的计划不能删除");
        }
        repository.delete(entity);
        recordMetric("delete", entity.getStatus());
    }

    @Transactional
    public CalibrationExperimentPlanReport get(String id) {
        CalibrationExperimentPlanEntity entity = requirePlan(id);
        reconcile(entity, LocalDateTime.now(clock));
        return report(entity);
    }

    @Transactional
    public List<CalibrationExperimentPlanReport> list(Integer requestedLimit) {
        int limit = requestedLimit == null || requestedLimit <= 0
                ? 50 : Math.min(MAX_LIST_SIZE, requestedLimit);
        List<CalibrationExperimentPlanReport> result = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now(clock);
        for (CalibrationExperimentPlanEntity entity : repository.findAllByOrderByCreatedAtDesc()) {
            if (result.size() >= limit) {
                break;
            }
            reconcile(entity, now);
            result.add(report(entity));
        }
        return result;
    }
    /**
     * 管理员提前运行计划；不受 scheduledAt 限制，但仍遵守全局单实验和告警安全闸门。
     */
    public CalibrationExperimentPlanReport runNow(String id) {
        CalibrationExperimentPlanEntity entity = requirePlan(id);
        if (STATUS_RUNNING.equals(entity.getStatus())) {
            throw ApiException.conflict("计划已关联运行中的实验");
        }
        if (!STATUS_PENDING.equals(entity.getStatus()) && !STATUS_FAILED.equals(entity.getStatus())) {
            throw ApiException.conflict("仅待运行或启动失败的计划可手动运行");
        }
        try {
            CalibrationExperimentReport experiment = experimentService.startForPlan(
                    toExperimentSpec(entity), entity.getCreatedBy(), entity.getId());
            return report(markRunning(entity, experiment, LocalDateTime.now(clock)));
        } catch (ApiException exception) {
            if (!isActiveExperimentConflict(exception)) {
                markFailed(entity, exception.getMessage(), LocalDateTime.now(clock));
            }
            throw exception;
        } catch (RuntimeException exception) {
            markFailed(entity, exception.getMessage(), LocalDateTime.now(clock));
            throw exception;
        }
    }

    /**
     * 扫描并启动到期计划；没有事务边界，确保单个计划启动失败不会回滚其他计划。
     */
    public List<PlanRunResult> runDue() {
        LocalDateTime now = LocalDateTime.now(clock);
        List<CalibrationExperimentPlanEntity> due = repository
                .findByStatusAndEnabledTrueAndScheduledAtLessThanEqualOrderByScheduledAtAsc(STATUS_PENDING, now);
        List<PlanRunResult> results = new ArrayList<>();
        for (CalibrationExperimentPlanEntity plan : due) {
            results.add(runDuePlan(plan, now));
        }
        return results;
    }

    private PlanRunResult runDuePlan(CalibrationExperimentPlanEntity plan, LocalDateTime now) {
        if (experimentRepository.findByActiveSlot(ACTIVE_SLOT).isPresent()) {
            return new PlanRunResult(plan.getId(), "DEFERRED", null,
                    plan.getStatus(), "已有运行中的校准实验");
        }
        try {
            CalibrationExperimentReport experiment = experimentService.startForPlan(
                    toExperimentSpec(plan), plan.getCreatedBy(), plan.getId());
            CalibrationExperimentPlanEntity saved = markRunning(plan, experiment, now);
            recordMetric("scheduled_start", saved.getStatus());
            return new PlanRunResult(saved.getId(), "STARTED", experiment.id(),
                    saved.getStatus(), null);
        } catch (ApiException exception) {
            if (isActiveExperimentConflict(exception)) {
                return new PlanRunResult(plan.getId(), "DEFERRED", null,
                        plan.getStatus(), exception.getMessage());
            }
            CalibrationExperimentPlanEntity saved = markFailed(plan, exception.getMessage(), now);
            recordMetric("scheduled_start_failed", saved.getStatus());
            return new PlanRunResult(saved.getId(), "FAILED", null,
                    saved.getStatus(), saved.getLastError());
        } catch (RuntimeException exception) {
            CalibrationExperimentPlanEntity saved = markFailed(plan, exception.getMessage(), now);
            recordMetric("scheduled_start_failed", saved.getStatus());
            return new PlanRunResult(saved.getId(), "FAILED", null,
                    saved.getStatus(), saved.getLastError());
        }
    }

    @Transactional
    public void syncRunningPlans() {
        LocalDateTime now = LocalDateTime.now(clock);
        for (CalibrationExperimentPlanEntity plan : repository.findByStatus(STATUS_RUNNING)) {
            reconcile(plan, now);
        }
    }

    @Transactional
    public Optional<CalibrationExperimentPlanReport> syncExperiment(CalibrationExperimentReport experiment) {
        if (experiment == null || experiment.id() == null) {
            return Optional.empty();
        }
        Optional<CalibrationExperimentPlanEntity> plan = repository.findByExperimentId(experiment.id());
        if (plan.isEmpty()) {
            return Optional.empty();
        }
        CalibrationExperimentPlanEntity entity = plan.get();
        reconcile(entity, LocalDateTime.now(clock));
        return Optional.of(report(entity));
    }

    private CalibrationExperimentPlanEntity markRunning(CalibrationExperimentPlanEntity entity,
                                                        CalibrationExperimentReport experiment,
                                                        LocalDateTime now) {
        entity.setStatus(STATUS_RUNNING);
        entity.setExperimentId(experiment.id());
        entity.setStartedAt(experiment.startedAt() == null ? now : experiment.startedAt());
        entity.setEndedAt(null);
        entity.setLastError(null);
        entity.setEnabled(true);
        entity.setUpdatedAt(now);
        try {
            return repository.save(entity);
        } catch (DataIntegrityViolationException exception) {
            throw ApiException.conflict("计划状态更新冲突");
        }
    }

    private CalibrationExperimentPlanEntity markFailed(CalibrationExperimentPlanEntity entity,
                                                       String message, LocalDateTime now) {
        entity.setStatus(STATUS_FAILED);
        entity.setLastError(truncate(message == null ? "计划启动失败" : message, MAX_ERROR_LENGTH));
        entity.setEndedAt(now);
        entity.setUpdatedAt(now);
        return repository.save(entity);
    }
    private void reconcile(CalibrationExperimentPlanEntity entity, LocalDateTime now) {
        if (entity.getExperimentId() == null || entity.getExperimentId().isBlank()) {
            return;
        }
        Optional<CalibrationExperimentEntity> experiment = experimentRepository.findById(entity.getExperimentId());
        if (experiment.isEmpty()) {
            return;
        }
        String experimentStatus = experiment.get().getStatus();
        if (experimentStatus == null || experimentStatus.equals(entity.getStatus())) {
            return;
        }
        if (STATUS_RUNNING.equals(entity.getStatus())
                || STATUS_COMPLETED.equals(entity.getStatus())
                || STATUS_CANCELLED.equals(entity.getStatus())) {
            entity.setStatus(experimentStatus);
            if (!STATUS_RUNNING.equals(experimentStatus)) {
                entity.setEndedAt(experiment.get().getEndedAt() == null
                        ? now : experiment.get().getEndedAt());
            }
            entity.setUpdatedAt(now);
            repository.save(entity);
        }
    }

    private CalibrationExperimentPlanReport report(CalibrationExperimentPlanEntity entity) {
        CalibrationExperimentReport experimentReport = null;
        if (entity.getExperimentId() != null && !entity.getExperimentId().isBlank()) {
            try {
                experimentReport = experimentService.get(entity.getExperimentId());
            } catch (RuntimeException ignored) {
                // 计划仍可读取；关联实验暂不可用时保留 experimentId。
            }
        }
        return new CalibrationExperimentPlanReport(
                entity.getId(), entity.getMode(), entity.getParameter(), entity.getCandidateValue(),
                entity.getCanaryPercent(), entity.getDurationMinutes(), entity.getMinSamples(),
                entity.getNotes() == null ? "" : entity.getNotes(),
                entity.isStopOnActiveAlert(), entity.isStopWhenMinSamplesReached(),
                entity.getMaxFailureRateIncrease(), entity.getMaxRateLimitRateIncrease(),
                entity.getMaxAbsoluteFailureRate(), entity.getMaxAbsoluteRateLimitRate(),
                entity.getMaxLatencyIncreaseRatio(), entity.getScheduledAt(), entity.isEnabled(),
                entity.getStatus(), entity.getExperimentId(), entity.getLastError(),
                entity.getCreatedBy(), entity.getCreatedAt(), entity.getStartedAt(),
                entity.getEndedAt(), entity.getUpdatedAt(), experimentReport);
    }

    private void apply(CalibrationExperimentPlanEntity entity, CalibrationExperimentSpec spec,
                       LocalDateTime scheduledAt) {
        entity.setMode(spec.mode());
        entity.setParameter(spec.parameter());
        entity.setCandidateValue(String.format(Locale.ROOT, "%.4f", spec.candidateValue()));
        entity.setCanaryPercent(spec.canaryPercent() == null ? 0 : spec.canaryPercent());
        entity.setDurationMinutes(spec.durationMinutes());
        entity.setMinSamples(spec.minSamples());
        entity.setNotes(spec.notes() == null ? "" : spec.notes());
        entity.setStopOnActiveAlert(Boolean.TRUE.equals(spec.stopOnActiveAlert()));
        entity.setStopWhenMinSamplesReached(Boolean.TRUE.equals(spec.stopWhenMinSamplesReached()));
        entity.setMaxFailureRateIncrease(spec.maxFailureRateIncrease());
        entity.setMaxRateLimitRateIncrease(spec.maxRateLimitRateIncrease());
        entity.setMaxAbsoluteFailureRate(spec.maxAbsoluteFailureRate());
        entity.setMaxAbsoluteRateLimitRate(spec.maxAbsoluteRateLimitRate());
        entity.setMaxLatencyIncreaseRatio(spec.maxLatencyIncreaseRatio());
        entity.setScheduledAt(scheduledAt);
        entity.setEnabled(true);
    }

    private CalibrationExperimentSpec toExperimentSpec(CalibrationExperimentPlanSpec spec) {
        if (spec == null) {
            return null;
        }
        return new CalibrationExperimentSpec(
                spec.mode(), spec.parameter(), spec.candidateValue(), spec.canaryPercent(),
                spec.durationMinutes(), spec.minSamples(), spec.notes(),
                spec.stopWhenMinSamplesReached(), spec.stopOnActiveAlert(),
                spec.maxFailureRateIncrease(), spec.maxRateLimitRateIncrease(),
                spec.maxAbsoluteFailureRate(), spec.maxAbsoluteRateLimitRate(),
                spec.maxLatencyIncreaseRatio());
    }

    private CalibrationExperimentSpec toExperimentSpec(CalibrationExperimentPlanEntity entity) {
        double candidate;
        try {
            candidate = Double.parseDouble(entity.getCandidateValue());
        } catch (NumberFormatException exception) {
            throw ApiException.conflict("计划候选值无法解析");
        }
        return new CalibrationExperimentSpec(
                entity.getMode(), entity.getParameter(), candidate, entity.getCanaryPercent(),
                entity.getDurationMinutes(), entity.getMinSamples(), entity.getNotes(),
                entity.isStopWhenMinSamplesReached(), entity.isStopOnActiveAlert(),
                entity.getMaxFailureRateIncrease(), entity.getMaxRateLimitRateIncrease(),
                entity.getMaxAbsoluteFailureRate(), entity.getMaxAbsoluteRateLimitRate(),
                entity.getMaxLatencyIncreaseRatio());
    }

    private LocalDateTime validateScheduledAt(LocalDateTime requested, LocalDateTime now) {
        if (requested == null) {
            throw ApiException.badRequest("scheduledAt 不能为空");
        }
        if (requested.isBefore(now)) {
            throw ApiException.badRequest("scheduledAt 不能早于当前时间");
        }
        int maxLeadDays = properties.getCalibration().getExperiment().getMaxPlanLeadDays();
        if (maxLeadDays > 0 && requested.isAfter(now.plusDays(maxLeadDays))) {
            throw ApiException.badRequest("scheduledAt 最多提前 " + maxLeadDays + " 天");
        }
        return requested;
    }

    private CalibrationExperimentPlanEntity requirePlan(String id) {
        if (id == null || id.isBlank()) {
            throw ApiException.badRequest("计划 ID 不能为空");
        }
        return repository.findById(id.trim())
                .orElseThrow(() -> ApiException.notFound("校准实验计划不存在"));
    }

    private boolean isActiveExperimentConflict(ApiException exception) {
        return exception.getStatus() != null
                && exception.getStatus().isSameCodeAs(HttpStatus.CONFLICT)
                && exception.getMessage() != null
                && exception.getMessage().contains("已有运行中的校准实验");
    }

    private void recordMetric(String action, String status) {
        if (metrics == null) {
            return;
        }
        try {
            metrics.recordCalibrationExperimentPlan(action, status);
        } catch (RuntimeException ignored) {
            // Prometheus 指标是旁路能力，不能影响计划管理。
        }
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }

    public record PlanRunResult(
            String planId,
            String action,
            String experimentId,
            String status,
            String error
    ) {
    }
}
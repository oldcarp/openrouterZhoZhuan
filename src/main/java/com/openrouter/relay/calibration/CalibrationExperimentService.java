package com.openrouter.relay.calibration;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.AlertEvaluator;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.scheduler.rule.SchedulingRuleConfiguration;
import com.openrouter.relay.scheduler.rule.SchedulingRuleService;
import com.openrouter.relay.scheduler.rule.SchedulingRuleSpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.openrouter.relay.calibration.CalibrationExperimentConstants.*;

@Service
public class CalibrationExperimentService {

    private static final Pattern SCHEDULING_WEIGHT =
            Pattern.compile("^scheduling\\.([a-z0-9_]+)\\.weight$");
    private static final Set<String> OBSERVATION_PARAMETERS = Set.of(
            "relay.upstream-concurrency.max-requests",
            "relay.context.recent-messages",
            "scheduling.traffic_performance.weight",
            "relay.alert.queue-rejection-rate",
            "relay.alert.entry-rate-limit-rate",
            "relay.alert.upstream-429-rate",
            "relay.alert.switch-rate",
            "relay.alert.upstream-error-rate",
            "relay.alert.minimum-samples",
            "relay.governance.traffic-retention-days"
    );
    private static final double WEIGHT_EPSILON = 1.0E-9D;
    private static final int MAX_NOTES_LENGTH = 512;
    private static final int MAX_LIST_SIZE = 100;

    private final CalibrationExperimentRepository repository;
    private final CalibrationExperimentObservationService observationService;
    private final SchedulingRuleService ruleService;
    private final AlertEvaluator alertEvaluator;
    private final RelayProperties properties;
    private final Clock clock;
    private final RelayMetrics metrics;

    @Autowired
    public CalibrationExperimentService(CalibrationExperimentRepository repository,
                                        CalibrationExperimentObservationService observationService,
                                        SchedulingRuleService ruleService,
                                        AlertEvaluator alertEvaluator,
                                        RelayProperties properties,
                                        RelayMetrics metrics) {
        this(repository, observationService, ruleService, alertEvaluator, properties,
                Clock.systemDefaultZone(), metrics);
    }

    CalibrationExperimentService(CalibrationExperimentRepository repository,
                                 CalibrationExperimentObservationService observationService,
                                 SchedulingRuleService ruleService,
                                 AlertEvaluator alertEvaluator,
                                 RelayProperties properties,
                                 Clock clock) {
        this(repository, observationService, ruleService, alertEvaluator, properties, clock, null);
    }

    CalibrationExperimentService(CalibrationExperimentRepository repository,
                                 CalibrationExperimentObservationService observationService,
                                 SchedulingRuleService ruleService,
                                 AlertEvaluator alertEvaluator,
                                 RelayProperties properties,
                                 Clock clock,
                                 RelayMetrics metrics) {
        this.repository = repository;
        this.observationService = observationService;
        this.ruleService = ruleService;
        this.alertEvaluator = alertEvaluator;
        this.properties = properties;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
        this.metrics = metrics;
    }

    @Transactional
    public CalibrationExperimentReport start(CalibrationExperimentSpec spec, String createdBy) {
        return startInternal(spec, createdBy, null);
    }

    @Transactional
    public CalibrationExperimentReport startForPlan(CalibrationExperimentSpec spec, String createdBy,
                                                     String planId) {
        if (planId == null || planId.isBlank()) {
            throw ApiException.badRequest("计划 ID 不能为空");
        }
        return startInternal(spec, createdBy, planId.trim());
    }
    /**
     * 校验并规范化实验参数，供定时计划复用；运行期仍会再次检查规则状态与全局安全闸门。
     */
    public CalibrationExperimentSpec normalizeSpec(CalibrationExperimentSpec spec) {
        if (spec == null) {
            throw ApiException.badRequest("实验配置不能为空");
        }
        RelayProperties.Calibration.Experiment config = properties.getCalibration().getExperiment();
        String mode = normalizeMode(spec.mode());
        String parameter = normalizeParameter(spec.parameter());
        Double candidate = validateCandidate(spec.candidateValue(), mode);
        if (MODE_CANARY.equals(mode)) {
            if (!SCHEDULING_WEIGHT.matcher(parameter).matches()) {
                throw ApiException.badRequest("CANARY 仅支持 scheduling.<rule>.weight");
            }
        } else if (!OBSERVATION_PARAMETERS.contains(parameter)
                && !SCHEDULING_WEIGHT.matcher(parameter).matches()) {
            throw ApiException.badRequest("OBSERVATION 仅支持校准报告中的已知参数");
        }
        int durationMinutes = validateDuration(spec.durationMinutes(), config);
        int minSamples = validateMinSamples(spec.minSamples(), config);
        int canaryPercent = MODE_CANARY.equals(mode)
                ? validateCanaryPercent(spec.canaryPercent(), config) : 0;
        String notes = truncate(spec.notes(), MAX_NOTES_LENGTH);
        boolean stopWhenMinSamplesReached = spec.stopWhenMinSamplesReached() == null
                ? config.isDefaultStopWhenMinSamplesReached() : spec.stopWhenMinSamplesReached();
        boolean stopOnActiveAlert = spec.stopOnActiveAlert() == null
                ? config.isDefaultStopOnActiveAlert() : spec.stopOnActiveAlert();
        return new CalibrationExperimentSpec(
                mode, parameter, candidate, canaryPercent, durationMinutes, minSamples, notes,
                stopWhenMinSamplesReached, stopOnActiveAlert,
                validateRateThreshold("maxFailureRateIncrease", spec.maxFailureRateIncrease()),
                validateRateThreshold("maxRateLimitRateIncrease", spec.maxRateLimitRateIncrease()),
                validateRateThreshold("maxAbsoluteFailureRate", spec.maxAbsoluteFailureRate()),
                validateRateThreshold("maxAbsoluteRateLimitRate", spec.maxAbsoluteRateLimitRate()),
                validateLatencyRatio(spec.maxLatencyIncreaseRatio()));
    }

    private CalibrationExperimentReport startInternal(CalibrationExperimentSpec rawSpec,
                                                       String createdBy, String planId) {
        CalibrationExperimentSpec spec = normalizeSpec(rawSpec);
        RelayProperties.Calibration.Experiment config = properties.getCalibration().getExperiment();
        if (activeAlertCount() > 0) {
            throw ApiException.conflict("存在激活告警，禁止启动校准实验");
        }
        if (repository.findByActiveSlot(ACTIVE_SLOT).isPresent()) {
            throw ApiException.conflict("已有运行中的校准实验");
        }

        LocalDateTime now = LocalDateTime.now(clock);
        CalibrationExperimentEntity entity = new CalibrationExperimentEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setMode(spec.mode());
        entity.setParameter(spec.parameter());
        entity.setCandidateValue(format(spec.candidateValue()));
        entity.setDurationMinutes(spec.durationMinutes());
        entity.setMinSamples(spec.minSamples());
        entity.setPlanId(planId);
        entity.setStopOnActiveAlert(spec.stopOnActiveAlert());
        entity.setStopWhenMinSamplesReached(spec.stopWhenMinSamplesReached());
        entity.setMaxFailureRateIncrease(spec.maxFailureRateIncrease());
        entity.setMaxRateLimitRateIncrease(spec.maxRateLimitRateIncrease());
        entity.setMaxAbsoluteFailureRate(spec.maxAbsoluteFailureRate());
        entity.setMaxAbsoluteRateLimitRate(spec.maxAbsoluteRateLimitRate());
        entity.setMaxLatencyIncreaseRatio(spec.maxLatencyIncreaseRatio());
        entity.setStatus(STATUS_RUNNING);
        entity.setActiveSlot(ACTIVE_SLOT);
        entity.setCreatedBy(truncate(createdBy, 64));
        entity.setNotes(spec.notes());
        entity.setCreatedAt(now);
        entity.setStartedAt(now);
        entity.setEndsAt(now.plusMinutes(spec.durationMinutes()));
        entity.setUpdatedAt(now);

        if (MODE_CANARY.equals(spec.mode())) {
            configureCanary(entity, spec.parameter(), spec.candidateValue(), spec.canaryPercent(), config);
        } else {
            entity.setCanaryPercent(0);
            entity.setPreviousOverridden(false);
        }
        try {
            CalibrationExperimentEntity saved = repository.saveAndFlush(entity);
            recordStarted(saved);
            return report(saved);
        } catch (DataIntegrityViolationException exception) {
            throw ApiException.conflict("已有运行中的校准实验");
        }
    }

    @Transactional(readOnly = true)
    public List<CalibrationExperimentReport> list(Integer requestedLimit) {
        int limit = requestedLimit == null || requestedLimit <= 0
                ? 50 : Math.min(MAX_LIST_SIZE, requestedLimit);
        return repository.findAllByOrderByStartedAtDesc().stream()
                .limit(limit)
                .map(this::report)
                .toList();
    }

    @Transactional(readOnly = true)
    public CalibrationExperimentReport get(String id) {
        return report(requireExperiment(id));
    }

    @Transactional
    public CalibrationExperimentEvaluation evaluate(String id) {
        return evaluateEntity(requireExperiment(id), LocalDateTime.now(clock));
    }

    @Transactional
    public Optional<CalibrationExperimentEvaluation> evaluateRunning() {
        Optional<CalibrationExperimentEntity> active = repository.findByActiveSlot(ACTIVE_SLOT);
        if (active.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(evaluateEntity(active.get(), LocalDateTime.now(clock)));
    }
    @Transactional
    public CalibrationExperimentReport stop(String id, String reason) {
        CalibrationExperimentEntity entity = requireExperiment(id);
        if (!STATUS_RUNNING.equals(entity.getStatus())) {
            throw ApiException.conflict("实验已结束，不能重复停止");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        String safeReason = truncate(reason, MAX_NOTES_LENGTH);
        if (safeReason == null || safeReason.isBlank()) {
            safeReason = "manual_stop";
        }
        if (MODE_CANARY.equals(entity.getMode()) && !restoreRuleIfUnchanged(entity)) {
            markRuleDrift(entity, now, "manual_stop_preserved_external_rule_change");
            return report(repository.save(entity));
        }
        entity.setStatus(STATUS_CANCELLED);
        entity.setOutcome("manual_cancelled");
        entity.setDecisionReason(safeReason);
        entity.setActiveSlot(null);
        entity.setEndedAt(now);
        entity.setUpdatedAt(now);
        CalibrationExperimentEntity saved = repository.save(entity);
        recordTransition(saved, "manual_stop");
        return report(saved);
    }

    @Transactional
    public CalibrationExperimentReport promote(String id) {
        CalibrationExperimentEntity entity = requireExperiment(id);
        if (!MODE_CANARY.equals(entity.getMode())
                || !STATUS_COMPLETED.equals(entity.getStatus())
                || !"candidate_eligible_for_review".equals(entity.getOutcome())) {
            throw ApiException.conflict("仅已安全完成且候选值可复核的 CANARY 实验可采纳");
        }
        if (activeAlertCount() > 0) {
            throw ApiException.conflict("存在激活告警，禁止采纳实验候选值");
        }
        double candidate = parseStoredCandidate(entity);
        ruleService.upsert(entity.getTargetRule(), new SchedulingRuleSpec(
                candidate, null, 0, true, "promoted calibration experiment " + entity.getId()));
        LocalDateTime now = LocalDateTime.now(clock);
        entity.setStatus(STATUS_PROMOTED);
        entity.setOutcome("candidate_promoted");
        entity.setDecisionReason("manual_promotion_after_experiment");
        entity.setPromotedAt(now);
        entity.setUpdatedAt(now);
        CalibrationExperimentEntity saved = repository.save(entity);
        recordTransition(saved, "promote");
        return report(saved);
    }

    private CalibrationExperimentEvaluation evaluateEntity(CalibrationExperimentEntity entity, LocalDateTime now) {
        if (!STATUS_RUNNING.equals(entity.getStatus())) {
            return new CalibrationExperimentEvaluation(report(entity), false, null);
        }
        CalibrationExperimentMetrics metricsSnapshot = observationService.metrics(entity.getId());
        String guardrailReason = guardrailBreach(entity, metricsSnapshot, activeAlertCount());
        if (guardrailReason != null) {
            String action = finish(entity, STATUS_ROLLED_BACK, "guardrail_breach", guardrailReason, now);
            return new CalibrationExperimentEvaluation(report(entity), true, action);
        }
        if (Boolean.TRUE.equals(entity.getStopWhenMinSamplesReached())) {
            if (MODE_CANARY.equals(entity.getMode())) {
                boolean enoughSamples = hasSamples(metricsSnapshot.control(), entity.getMinSamples())
                        && hasSamples(metricsSnapshot.treatment(), entity.getMinSamples());
                if (enoughSamples) {
                    String action = finish(entity, STATUS_COMPLETED, "candidate_eligible_for_review",
                            "target_samples_reached", now);
                    return new CalibrationExperimentEvaluation(report(entity), true, action);
                }
            } else if (hasSamples(metricsSnapshot.observation(), entity.getMinSamples())) {
                String action = finish(entity, STATUS_COMPLETED, "observation_completed",
                        "target_samples_reached", now);
                return new CalibrationExperimentEvaluation(report(entity), true, action);
            }
        }
        if (!now.isBefore(entity.getEndsAt())) {
            if (MODE_CANARY.equals(entity.getMode())) {
                boolean enoughSamples = hasSamples(metricsSnapshot.control(), entity.getMinSamples())
                        && hasSamples(metricsSnapshot.treatment(), entity.getMinSamples());
                String action = enoughSamples
                        ? finish(entity, STATUS_COMPLETED, "candidate_eligible_for_review",
                        "target_samples_reached_and_guardrails_passed", now)
                        : finish(entity, STATUS_COMPLETED, "inconclusive_insufficient_samples",
                        "duration_elapsed_before_min_samples", now);
                return new CalibrationExperimentEvaluation(report(entity), true, action);
            }
            boolean enoughSamples = hasSamples(metricsSnapshot.observation(), entity.getMinSamples());
            String action = enoughSamples
                    ? finish(entity, STATUS_COMPLETED, "observation_completed",
                    "observation_window_clean", now)
                    : finish(entity, STATUS_COMPLETED, "inconclusive_insufficient_samples",
                    "duration_elapsed_before_min_samples", now);
            return new CalibrationExperimentEvaluation(report(entity), true, action);
        }
        return new CalibrationExperimentEvaluation(report(entity), false, null);
    }

    private String finish(CalibrationExperimentEntity entity, String status, String outcome,
                          String reason, LocalDateTime now) {
        if (MODE_CANARY.equals(entity.getMode()) && !restoreRuleIfUnchanged(entity)) {
            markRuleDrift(entity, now, "scheduling_rule_modified_during_experiment");
            repository.save(entity);
            return "rule_drift_detected";
        }
        entity.setStatus(status);
        entity.setOutcome(outcome);
        entity.setDecisionReason(reason);
        entity.setActiveSlot(null);
        entity.setEndedAt(now);
        entity.setUpdatedAt(now);
        repository.save(entity);
        String action = STATUS_ROLLED_BACK.equals(status) ? "rollback" : "complete";
        recordTransition(entity, action);
        return action;
    }

    private void markRuleDrift(CalibrationExperimentEntity entity, LocalDateTime now, String reason) {
        entity.setStatus(STATUS_FAILED);
        entity.setOutcome("rule_drift_detected");
        entity.setDecisionReason(reason);
        entity.setActiveSlot(null);
        entity.setEndedAt(now);
        entity.setUpdatedAt(now);
        recordTransition(entity, "rule_drift_detected");
    }
    private void configureCanary(CalibrationExperimentEntity entity, String parameter, double candidate,
                                 Integer requestedCanaryPercent,
                                 RelayProperties.Calibration.Experiment config) {
        Matcher matcher = SCHEDULING_WEIGHT.matcher(parameter);
        if (!matcher.matches()) {
            throw ApiException.badRequest("CANARY 仅支持 scheduling.<rule>.weight");
        }
        String ruleName = matcher.group(1);
        SchedulingRuleConfiguration current = ruleService.getFresh(ruleName);
        if (!current.enabled()) {
            throw ApiException.conflict("目标调度规则已停用，禁止启动实验");
        }
        if (current.canaryPercent() > 0) {
            throw ApiException.conflict("目标调度规则已有灰度配置，禁止覆盖");
        }
        if (Math.abs(current.baseWeight() - candidate) <= WEIGHT_EPSILON) {
            throw ApiException.badRequest("candidateValue 必须与当前基础权重不同");
        }
        int maxPercent = Math.max(1, Math.min(100, config.getMaxCanaryPercent()));
        int defaultPercent = Math.max(1, Math.min(maxPercent, config.getDefaultCanaryPercent()));
        int canaryPercent = requestedCanaryPercent == null ? defaultPercent : requestedCanaryPercent;
        if (canaryPercent < 1 || canaryPercent > maxPercent) {
            throw ApiException.badRequest("canaryPercent 必须在 1 到 " + maxPercent + " 之间");
        }

        entity.setTargetRule(ruleName);
        entity.setBaselineValue(format(current.baseWeight()));
        entity.setCanaryPercent(canaryPercent);
        entity.setPreviousOverridden(current.overridden());
        entity.setPreviousBaseWeight(current.baseWeight());
        entity.setPreviousCanaryWeight(current.canaryWeight());
        entity.setPreviousCanaryPercent(current.canaryPercent());
        entity.setPreviousEnabled(current.enabled());
        entity.setPreviousDescription(current.description());
        entity.setAppliedBaseWeight(current.baseWeight());
        entity.setAppliedCanaryWeight(candidate);
        entity.setAppliedCanaryPercent(canaryPercent);
        ruleService.upsert(ruleName, new SchedulingRuleSpec(
                current.baseWeight(), candidate, canaryPercent, true,
                "calibration experiment " + entity.getId()));
    }

    private boolean restoreRuleIfUnchanged(CalibrationExperimentEntity entity) {
        SchedulingRuleConfiguration current = ruleService.getFresh(entity.getTargetRule());
        if (!matchesApplied(entity, current)) {
            return false;
        }
        if (!entity.isPreviousOverridden()) {
            ruleService.reset(entity.getTargetRule());
        } else {
            ruleService.upsert(entity.getTargetRule(), new SchedulingRuleSpec(
                    entity.getPreviousBaseWeight(),
                    entity.getPreviousCanaryWeight(),
                    entity.getPreviousCanaryPercent(),
                    entity.getPreviousEnabled(),
                    entity.getPreviousDescription()));
        }
        return true;
    }

    private boolean matchesApplied(CalibrationExperimentEntity entity, SchedulingRuleConfiguration current) {
        if (!current.overridden() || !current.enabled()
                || entity.getAppliedBaseWeight() == null || entity.getAppliedCanaryWeight() == null
                || entity.getAppliedCanaryPercent() == null) {
            return false;
        }
        boolean baseMatches = Math.abs(current.baseWeight() - entity.getAppliedBaseWeight()) <= WEIGHT_EPSILON;
        boolean canaryMatches = current.canaryWeight() != null
                && Math.abs(current.canaryWeight() - entity.getAppliedCanaryWeight()) <= WEIGHT_EPSILON;
        boolean percentMatches = current.canaryPercent() == entity.getAppliedCanaryPercent();
        boolean descriptionMatches = ("calibration experiment " + entity.getId())
                .equals(current.description());
        return baseMatches && canaryMatches && percentMatches && descriptionMatches;
    }

    private String guardrailBreach(CalibrationExperimentEntity entity,
                                   CalibrationExperimentMetrics metricsSnapshot, int activeAlerts) {
        CalibrationExperimentReport.Guardrails guardrails = effectiveGuardrails(entity);
        boolean stopOnAlert = entity.getStopOnActiveAlert() == null
                ? properties.getCalibration().getExperiment().isDefaultStopOnActiveAlert()
                : entity.getStopOnActiveAlert();
        if (stopOnAlert && activeAlerts > 0) {
            return "active_alert_during_experiment";
        }
        int guardrailSamples = guardrails.guardrailMinSamples();
        List<String> reasons = new ArrayList<>();
        if (MODE_CANARY.equals(entity.getMode())) {
            CalibrationExperimentMetrics.VariantMetrics control = metricsSnapshot.control();
            CalibrationExperimentMetrics.VariantMetrics treatment = metricsSnapshot.treatment();
            if (!hasSamples(control, guardrailSamples) || !hasSamples(treatment, guardrailSamples)) {
                return null;
            }
            if (treatment.failureRate() > control.failureRate() + guardrails.maxFailureRateIncrease()
                    || treatment.failureRate() > guardrails.maxAbsoluteFailureRate()) {
                reasons.add("treatment_failure_rate_guardrail");
            }
            if (treatment.rateLimitRate() > control.rateLimitRate() + guardrails.maxRateLimitRateIncrease()
                    || treatment.rateLimitRate() > guardrails.maxAbsoluteRateLimitRate()) {
                reasons.add("treatment_rate_limit_guardrail");
            }
            if (control.averageLatencyMillis() > 0.0D
                    && treatment.averageLatencyMillis()
                    > control.averageLatencyMillis() * guardrails.maxLatencyIncreaseRatio()) {
                reasons.add("treatment_latency_guardrail");
            }
        } else {
            CalibrationExperimentMetrics.VariantMetrics observation = metricsSnapshot.observation();
            if (!hasSamples(observation, guardrailSamples)) {
                return null;
            }
            if (observation.failureRate() > guardrails.maxAbsoluteFailureRate()) {
                reasons.add("observation_failure_rate_guardrail");
            }
            if (observation.rateLimitRate() > guardrails.maxAbsoluteRateLimitRate()) {
                reasons.add("observation_rate_limit_guardrail");
            }
        }
        return reasons.isEmpty() ? null : String.join(",", reasons);
    }
    private CalibrationExperimentReport report(CalibrationExperimentEntity entity) {
        RelayProperties.Calibration.Experiment config = properties.getCalibration().getExperiment();
        return new CalibrationExperimentReport(
                entity.getId(), entity.getMode(), entity.getParameter(), entity.getTargetRule(),
                entity.getBaselineValue(), entity.getCandidateValue(), entity.getCanaryPercent(),
                entity.getDurationMinutes(), entity.getMinSamples(), entity.getStatus(), entity.getOutcome(),
                entity.getDecisionReason(),
                MODE_CANARY.equals(entity.getMode()) && STATUS_RUNNING.equals(entity.getStatus()),
                entity.getCreatedBy(), entity.getNotes() == null ? "" : entity.getNotes(),
                entity.getCreatedAt(), entity.getStartedAt(), entity.getEndsAt(), entity.getEndedAt(),
                entity.getPromotedAt(), observationService.metrics(entity.getId()),
                effectiveGuardrails(entity),
                entity.getPlanId(),
                entity.getStopOnActiveAlert() == null
                        ? config.isDefaultStopOnActiveAlert() : entity.getStopOnActiveAlert(),
                entity.getStopWhenMinSamplesReached() == null
                        ? config.isDefaultStopWhenMinSamplesReached()
                        : entity.getStopWhenMinSamplesReached());
    }

    private CalibrationExperimentReport.Guardrails effectiveGuardrails(CalibrationExperimentEntity entity) {
        RelayProperties.Calibration.Experiment config = properties.getCalibration().getExperiment();
        int guardrailSamples = Math.max(1,
                Math.min(entity.getMinSamples(), Math.max(1, config.getMinSamplesFloor())));
        return new CalibrationExperimentReport.Guardrails(
                guardrailSamples,
                entity.getMaxFailureRateIncrease() == null
                        ? config.getMaxFailureRateIncrease() : entity.getMaxFailureRateIncrease(),
                entity.getMaxRateLimitRateIncrease() == null
                        ? config.getMaxRateLimitRateIncrease() : entity.getMaxRateLimitRateIncrease(),
                entity.getMaxAbsoluteFailureRate() == null
                        ? config.getMaxAbsoluteFailureRate() : entity.getMaxAbsoluteFailureRate(),
                entity.getMaxAbsoluteRateLimitRate() == null
                        ? config.getMaxAbsoluteRateLimitRate() : entity.getMaxAbsoluteRateLimitRate(),
                entity.getMaxLatencyIncreaseRatio() == null
                        ? config.getMaxLatencyIncreaseRatio() : entity.getMaxLatencyIncreaseRatio());
    }

    private CalibrationExperimentEntity requireExperiment(String id) {
        if (id == null || id.isBlank()) {
            throw ApiException.badRequest("实验 ID 不能为空");
        }
        return repository.findById(id.trim())
                .orElseThrow(() -> ApiException.notFound("校准实验不存在"));
    }

    private int activeAlertCount() {
        if (alertEvaluator == null) {
            return 0;
        }
        return (int) alertEvaluator.statuses().stream()
                .filter(AlertEvaluator.AlertStatus::active)
                .count();
    }

    private void recordStarted(CalibrationExperimentEntity entity) {
        if (metrics == null) {
            return;
        }
        try {
            metrics.recordCalibrationExperimentStarted(entity.getId(), entity.getMode());
        } catch (RuntimeException ignored) {
            // Prometheus 指标是旁路能力，不能影响实验启动。
        }
    }

    private void recordTransition(CalibrationExperimentEntity entity, String action) {
        if (metrics == null) {
            return;
        }
        try {
            metrics.recordCalibrationExperimentTransition(entity.getId(), entity.getMode(),
                    entity.getStatus(), entity.getOutcome(), action);
        } catch (RuntimeException ignored) {
            // Prometheus 指标是旁路能力，不能影响实验状态转换。
        }
    }

    private String normalizeMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return MODE_CANARY;
        }
        String mode = rawMode.trim().toUpperCase(Locale.ROOT);
        if (!MODE_CANARY.equals(mode) && !MODE_OBSERVATION.equals(mode)) {
            throw ApiException.badRequest("mode 仅支持 CANARY 或 OBSERVATION");
        }
        return mode;
    }

    private String normalizeParameter(String rawParameter) {
        if (rawParameter == null || rawParameter.isBlank()) {
            throw ApiException.badRequest("parameter 不能为空");
        }
        String parameter = rawParameter.trim().toLowerCase(Locale.ROOT);
        if (parameter.length() > 128) {
            throw ApiException.badRequest("parameter 过长");
        }
        return parameter;
    }
    private Double validateCandidate(Double rawCandidate, String mode) {
        if (rawCandidate == null || !Double.isFinite(rawCandidate)) {
            throw ApiException.badRequest("candidateValue 必须是有限数值");
        }
        if (rawCandidate < 0.0D) {
            throw ApiException.badRequest("candidateValue 不能小于 0");
        }
        if (MODE_CANARY.equals(mode) && rawCandidate > 100.0D) {
            throw ApiException.badRequest("CANARY candidateValue 必须在 0 到 100 之间");
        }
        return rawCandidate;
    }

    private int validateDuration(Integer requestedDuration, RelayProperties.Calibration.Experiment config) {
        int max = Math.max(1, config.getMaxDurationMinutes());
        int defaultDuration = Math.max(1, Math.min(max, config.getDefaultDurationMinutes()));
        int duration = requestedDuration == null ? defaultDuration : requestedDuration;
        if (duration < 1 || duration > max) {
            throw ApiException.badRequest("durationMinutes 必须在 1 到 " + max + " 之间");
        }
        return duration;
    }

    private int validateMinSamples(Integer requestedMinSamples, RelayProperties.Calibration.Experiment config) {
        int floor = Math.max(1, config.getMinSamplesFloor());
        int defaultSamples = Math.max(floor, config.getDefaultMinSamples());
        int minSamples = requestedMinSamples == null ? defaultSamples : requestedMinSamples;
        if (minSamples < floor || minSamples > 1_000_000) {
            throw ApiException.badRequest("minSamples 必须在 " + floor + " 到 1000000 之间");
        }
        return minSamples;
    }

    private int validateCanaryPercent(Integer requestedCanaryPercent,
                                      RelayProperties.Calibration.Experiment config) {
        int maxPercent = Math.max(1, Math.min(100, config.getMaxCanaryPercent()));
        int defaultPercent = Math.max(1, Math.min(maxPercent, config.getDefaultCanaryPercent()));
        int canaryPercent = requestedCanaryPercent == null ? defaultPercent : requestedCanaryPercent;
        if (canaryPercent < 1 || canaryPercent > maxPercent) {
            throw ApiException.badRequest("canaryPercent 必须在 1 到 " + maxPercent + " 之间");
        }
        return canaryPercent;
    }

    private Double validateRateThreshold(String field, Double value) {
        if (value == null) {
            return null;
        }
        if (!Double.isFinite(value) || value < 0.0D || value > 1.0D) {
            throw ApiException.badRequest(field + " 必须在 0 到 1 之间");
        }
        return value;
    }

    private Double validateLatencyRatio(Double value) {
        if (value == null) {
            return null;
        }
        if (!Double.isFinite(value) || value < 0.1D || value > 1_000.0D) {
            throw ApiException.badRequest("maxLatencyIncreaseRatio 必须在 0.1 到 1000 之间");
        }
        return value;
    }

    private double parseStoredCandidate(CalibrationExperimentEntity entity) {
        try {
            double value = Double.parseDouble(entity.getCandidateValue());
            if (!Double.isFinite(value)) {
                throw new NumberFormatException("non-finite");
            }
            return value;
        } catch (NumberFormatException exception) {
            throw ApiException.conflict("实验候选值无法解析");
        }
    }

    private boolean hasSamples(CalibrationExperimentMetrics.VariantMetrics metricsSnapshot, int minimum) {
        return metricsSnapshot != null && metricsSnapshot.attempts() >= Math.max(1, minimum);
    }

    private String format(double value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }
}
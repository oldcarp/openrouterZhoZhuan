package com.openrouter.relay.calibration;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.RelayMetrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CalibrationExperimentPlanServiceTest {

    private final CalibrationExperimentPlanRepository planRepository =
            mock(CalibrationExperimentPlanRepository.class);
    private final CalibrationExperimentRepository experimentRepository =
            mock(CalibrationExperimentRepository.class);
    private final CalibrationExperimentService experimentService = mock(CalibrationExperimentService.class);
    private final RelayMetrics metrics = mock(RelayMetrics.class);
    private final RelayProperties properties = new RelayProperties();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-21T01:00:00Z"), ZoneOffset.UTC);
    private final Map<String, CalibrationExperimentPlanEntity> plans = new LinkedHashMap<>();
    private final Map<String, CalibrationExperimentEntity> experiments = new LinkedHashMap<>();
    private final Map<String, CalibrationExperimentReport> experimentReports = new LinkedHashMap<>();
    private CalibrationExperimentPlanService service;

    @BeforeEach
    void setUp() {
        when(planRepository.saveAndFlush(any())).thenAnswer(invocation -> savePlan(invocation.getArgument(0)));
        when(planRepository.save(any())).thenAnswer(invocation -> savePlan(invocation.getArgument(0)));
        when(planRepository.findById(anyString())).thenAnswer(invocation ->
                Optional.ofNullable(plans.get(invocation.getArgument(0))));
        when(planRepository.findAllByOrderByCreatedAtDesc()).thenAnswer(invocation ->
                new ArrayList<>(plans.values()));
        when(planRepository.findByStatus(anyString())).thenAnswer(invocation -> plans.values().stream()
                .filter(plan -> invocation.getArgument(0).equals(plan.getStatus()))
                .toList());
        when(planRepository.findByExperimentId(anyString())).thenAnswer(invocation -> plans.values().stream()
                .filter(plan -> invocation.getArgument(0).equals(plan.getExperimentId()))
                .findFirst());
        when(planRepository.findByStatusAndEnabledTrueAndScheduledAtLessThanEqualOrderByScheduledAtAsc(
                anyString(), any())).thenAnswer(invocation -> plans.values().stream()
                .filter(plan -> invocation.getArgument(0).equals(plan.getStatus()))
                .filter(CalibrationExperimentPlanEntity::isEnabled)
                .filter(plan -> !plan.getScheduledAt().isAfter(invocation.getArgument(1)))
                .toList());
        when(experimentRepository.findByActiveSlot("ACTIVE")).thenReturn(Optional.empty());
        when(experimentRepository.findById(anyString())).thenAnswer(invocation ->
                Optional.ofNullable(experiments.get(invocation.getArgument(0))));
        when(experimentService.normalizeSpec(any())).thenAnswer(invocation ->
                normalize(invocation.getArgument(0)));
        when(experimentService.get(anyString())).thenAnswer(invocation -> {
            CalibrationExperimentReport report = experimentReports.get(invocation.getArgument(0));
            if (report == null) {
                experiments.putIfAbsent(invocation.getArgument(0),
                        entity(invocation.getArgument(0), "COMPLETED", LocalDateTime.now(clock)));
                report = reportFromEntity(experiments.get(invocation.getArgument(0)));
                experimentReports.put(report.id(), report);
            }
            return report;
        });
        service = new CalibrationExperimentPlanService(planRepository, experimentRepository,
                experimentService, properties, metrics, clock);
    }

    @Test
    void createsPendingPlanWithNormalizedStopConditions() {
        LocalDateTime scheduledAt = LocalDateTime.now(clock).plusHours(1);
        CalibrationExperimentPlanReport report = service.create(new CalibrationExperimentPlanSpec(
                "OBSERVATION", "relay.alert.minimum-samples", 20.0D, null, 30, 5, "observe",
                true, false, null, null, 0.15D, null, null, scheduledAt), "admin");

        assertThat(report.status()).isEqualTo("PENDING");
        assertThat(report.enabled()).isTrue();
        assertThat(report.mode()).isEqualTo("OBSERVATION");
        assertThat(report.candidateValue()).isEqualTo("20.0000");
        assertThat(report.canaryPercent()).isZero();
        assertThat(report.scheduledAt()).isEqualTo(scheduledAt);
        assertThat(report.stopWhenMinSamplesReached()).isTrue();
        assertThat(report.stopOnActiveAlert()).isFalse();
        assertThat(report.maxAbsoluteFailureRate()).isEqualTo(0.15D);
        assertThat(report.createdBy()).isEqualTo("admin");
        verify(metrics).recordCalibrationExperimentPlan("create", "PENDING");
    }

    @Test
    void rejectsMissingPastOrExcessiveSchedule() {
        LocalDateTime now = LocalDateTime.now(clock);
        CalibrationExperimentPlanSpec base = new CalibrationExperimentPlanSpec(
                "OBSERVATION", "relay.alert.minimum-samples", 20.0D, null, 30, 5, null,
                null, null, null, null, null, null, null, null);
        assertBadRequest(() -> service.create(base, "admin"), "scheduledAt");
        assertBadRequest(() -> service.create(withSchedule(base, now.minusSeconds(1)), "admin"),
                "scheduledAt");
        assertBadRequest(() -> service.create(withSchedule(base, now.plusDays(31)), "admin"),
                "最多提前");
        assertThat(plans).isEmpty();
    }

    @Test
    void updatesAndCancelsOnlyPendingPlan() {
        LocalDateTime scheduledAt = LocalDateTime.now(clock).plusHours(1);
        CalibrationExperimentPlanReport created = service.create(new CalibrationExperimentPlanSpec(
                "OBSERVATION", "relay.alert.minimum-samples", 20.0D, null, 30, 5, "one",
                null, null, null, null, null, null, null, scheduledAt), "admin");
        CalibrationExperimentPlanReport updated = service.update(created.id(),
                new CalibrationExperimentPlanSpec("OBSERVATION", "relay.alert.minimum-samples",
                        25.0D, null, 45, 6, "two", null, null, null, null, null, null, null,
                        scheduledAt.plusHours(1)));
        assertThat(updated.notes()).isEqualTo("two");
        assertThat(updated.candidateValue()).isEqualTo("25.0000");
        assertThat(updated.durationMinutes()).isEqualTo(45);

        CalibrationExperimentPlanReport cancelled = service.cancel(created.id());
        assertThat(cancelled.status()).isEqualTo("CANCELLED");
        assertThat(cancelled.enabled()).isFalse();
        assertConflict(() -> service.update(created.id(), new CalibrationExperimentPlanSpec(
                "OBSERVATION", "relay.alert.minimum-samples", 20.0D, null, 30, 5, null,
                null, null, null, null, null, null, null, scheduledAt)), "仅待运行计划可修改");
    }
    @Test
    void runsDuePlanAndMarksRunning() {
        CalibrationExperimentPlanReport created = createObservationPlan();
        plans.get(created.id()).setScheduledAt(LocalDateTime.now(clock).minusSeconds(1));
        CalibrationExperimentReport running = runningReport("exp-1");
        experimentReports.put(running.id(), running);
        when(experimentService.startForPlan(any(), eq("admin"), eq(created.id()))).thenReturn(running);

        List<CalibrationExperimentPlanService.PlanRunResult> results = service.runDue();

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.action()).isEqualTo("STARTED");
            assertThat(result.experimentId()).isEqualTo("exp-1");
            assertThat(result.status()).isEqualTo("RUNNING");
        });
        CalibrationExperimentPlanEntity stored = plans.get(created.id());
        assertThat(stored.getStatus()).isEqualTo("RUNNING");
        assertThat(stored.getExperimentId()).isEqualTo("exp-1");
        verify(metrics).recordCalibrationExperimentPlan("scheduled_start", "RUNNING");
    }

    @Test
    void defersDuePlanWhenAnotherExperimentIsActive() {
        CalibrationExperimentPlanReport created = createObservationPlan();
        plans.get(created.id()).setScheduledAt(LocalDateTime.now(clock).minusSeconds(1));
        experiments.put("active-exp", entity("active-exp", "RUNNING", null));
        when(experimentRepository.findByActiveSlot("ACTIVE"))
                .thenReturn(Optional.of(experiments.get("active-exp")));

        List<CalibrationExperimentPlanService.PlanRunResult> results = service.runDue();

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.action()).isEqualTo("DEFERRED");
            assertThat(result.status()).isEqualTo("PENDING");
        });
        assertThat(plans.get(created.id()).getStatus()).isEqualTo("PENDING");
        verify(experimentService, never()).startForPlan(any(), anyString(), anyString());
    }

    @Test
    void marksDuePlanFailedWhenExperimentStartIsRejected() {
        CalibrationExperimentPlanReport created = createObservationPlan();
        plans.get(created.id()).setScheduledAt(LocalDateTime.now(clock).minusSeconds(1));
        when(experimentService.startForPlan(any(), eq("admin"), eq(created.id())))
                .thenThrow(ApiException.conflict("目标调度规则已停用，禁止启动实验"));

        List<CalibrationExperimentPlanService.PlanRunResult> results = service.runDue();

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.action()).isEqualTo("FAILED");
            assertThat(result.status()).isEqualTo("FAILED");
            assertThat(result.error()).contains("目标调度规则已停用");
        });
        CalibrationExperimentPlanEntity stored = plans.get(created.id());
        assertThat(stored.getStatus()).isEqualTo("FAILED");
        assertThat(stored.getLastError()).contains("目标调度规则已停用");
        assertThat(stored.getEndedAt()).isEqualTo(LocalDateTime.now(clock));
        verify(metrics).recordCalibrationExperimentPlan("scheduled_start_failed", "FAILED");
    }

    @Test
    void reconcilesRunningPlanWithLinkedExperimentTerminalState() {
        CalibrationExperimentPlanReport created = createObservationPlan();
        CalibrationExperimentPlanEntity plan = plans.get(created.id());
        plan.setStatus("RUNNING");
        plan.setExperimentId("exp-done");
        CalibrationExperimentEntity done = entity("exp-done", "COMPLETED",
                LocalDateTime.now(clock).minusMinutes(1));
        experiments.put(done.getId(), done);
        CalibrationExperimentReport report = reportFromEntity(done);
        experimentReports.put(report.id(), report);

        CalibrationExperimentPlanReport loaded = service.get(created.id());

        assertThat(loaded.status()).isEqualTo("COMPLETED");
        assertThat(loaded.endedAt()).isEqualTo(done.getEndedAt());
        assertThat(loaded.experiment().id()).isEqualTo("exp-done");
        verify(planRepository, org.mockito.Mockito.atLeastOnce()).save(plan);
    }

    @Test
    void manualRunRejectsCancelledPlanAndTerminalStates() {
        CalibrationExperimentPlanReport created = createObservationPlan();
        service.cancel(created.id());

        assertConflict(() -> service.runNow(created.id()), "仅待运行或启动失败的计划可手动运行");
        assertThatThrownBy(() -> service.delete("missing"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("校准实验计划不存在")
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(404));
    }

    private CalibrationExperimentPlanReport createObservationPlan() {
        return service.create(new CalibrationExperimentPlanSpec(
                "OBSERVATION", "relay.alert.minimum-samples", 20.0D, null, 30, 5, "scheduled",
                null, null, null, null, null, null, null,
                LocalDateTime.now(clock).plusHours(1)), "admin");
    }

    private CalibrationExperimentPlanSpec withSchedule(CalibrationExperimentPlanSpec spec,
                                                       LocalDateTime scheduledAt) {
        return new CalibrationExperimentPlanSpec(spec.mode(), spec.parameter(), spec.candidateValue(),
                spec.canaryPercent(), spec.durationMinutes(), spec.minSamples(), spec.notes(),
                spec.stopWhenMinSamplesReached(), spec.stopOnActiveAlert(),
                spec.maxFailureRateIncrease(), spec.maxRateLimitRateIncrease(),
                spec.maxAbsoluteFailureRate(), spec.maxAbsoluteRateLimitRate(),
                spec.maxLatencyIncreaseRatio(), scheduledAt);
    }

    private CalibrationExperimentSpec normalize(CalibrationExperimentSpec spec) {
        if (spec == null) {
            throw ApiException.badRequest("实验配置不能为空");
        }
        String mode = spec.mode() == null ? "CANARY" : spec.mode().trim().toUpperCase();
        return new CalibrationExperimentSpec(mode, spec.parameter().trim().toLowerCase(),
                spec.candidateValue(), "CANARY".equals(mode)
                        ? (spec.canaryPercent() == null ? 10 : spec.canaryPercent()) : 0,
                spec.durationMinutes() == null ? 60 : spec.durationMinutes(),
                spec.minSamples() == null ? 5 : spec.minSamples(),
                spec.notes() == null ? "" : spec.notes(),
                spec.stopWhenMinSamplesReached() != null && spec.stopWhenMinSamplesReached(),
                spec.stopOnActiveAlert() == null || spec.stopOnActiveAlert(),
                spec.maxFailureRateIncrease(), spec.maxRateLimitRateIncrease(),
                spec.maxAbsoluteFailureRate(), spec.maxAbsoluteRateLimitRate(),
                spec.maxLatencyIncreaseRatio());
    }

    private CalibrationExperimentPlanEntity savePlan(CalibrationExperimentPlanEntity entity) {
        plans.put(entity.getId(), entity);
        return entity;
    }

    private CalibrationExperimentEntity entity(String id, String status, LocalDateTime endedAt) {
        CalibrationExperimentEntity entity = new CalibrationExperimentEntity();
        entity.setId(id);
        entity.setMode("OBSERVATION");
        entity.setParameter("relay.alert.minimum-samples");
        entity.setCandidateValue("20.0000");
        entity.setDurationMinutes(30);
        entity.setMinSamples(5);
        entity.setStatus(status);
        entity.setOutcome("COMPLETED".equals(status) ? "observation_completed" : null);
        entity.setDecisionReason("test");
        entity.setNotes("");
        entity.setCreatedAt(LocalDateTime.now(clock).minusMinutes(5));
        entity.setStartedAt(LocalDateTime.now(clock).minusMinutes(4));
        entity.setEndsAt(LocalDateTime.now(clock).minusMinutes(1));
        entity.setEndedAt(endedAt);
        entity.setUpdatedAt(LocalDateTime.now(clock));
        return entity;
    }

    private CalibrationExperimentReport runningReport(String id) {
        return reportFromEntity(entity(id, "RUNNING", null));
    }

    private CalibrationExperimentReport reportFromEntity(CalibrationExperimentEntity entity) {
        return new CalibrationExperimentReport(
                entity.getId(), entity.getMode(), entity.getParameter(), entity.getTargetRule(),
                entity.getBaselineValue(), entity.getCandidateValue(), entity.getCanaryPercent(),
                entity.getDurationMinutes(), entity.getMinSamples(), entity.getStatus(), entity.getOutcome(),
                entity.getDecisionReason(), false, entity.getCreatedBy(), entity.getNotes(),
                entity.getCreatedAt(), entity.getStartedAt(), entity.getEndsAt(), entity.getEndedAt(),
                entity.getPromotedAt(), new CalibrationExperimentMetrics(null, null, null),
                new CalibrationExperimentReport.Guardrails(5, 0.05D, 0.03D, 0.2D, 0.1D, 1.5D),
                entity.getPlanId(), true, false);
    }

    private void assertBadRequest(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,
                                  String message) {
        assertThatThrownBy(action).isInstanceOf(ApiException.class).hasMessageContaining(message)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(400));
    }

    private void assertConflict(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,
                                String message) {
        assertThatThrownBy(action).isInstanceOf(ApiException.class).hasMessageContaining(message)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(409));
    }
}
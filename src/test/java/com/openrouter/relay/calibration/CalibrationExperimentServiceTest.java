package com.openrouter.relay.calibration;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.AlertEvaluator;
import com.openrouter.relay.scheduler.rule.SchedulingRuleConfiguration;
import com.openrouter.relay.scheduler.rule.SchedulingRuleService;
import com.openrouter.relay.scheduler.rule.SchedulingRuleSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.openrouter.relay.calibration.CalibrationExperimentConstants.MODE_CANARY;
import static com.openrouter.relay.calibration.CalibrationExperimentConstants.MODE_OBSERVATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CalibrationExperimentServiceTest {

    private final CalibrationExperimentRepository repository = mock(CalibrationExperimentRepository.class);
    private final CalibrationExperimentObservationService observationService =
            mock(CalibrationExperimentObservationService.class);
    private final SchedulingRuleService ruleService = mock(SchedulingRuleService.class);
    private final AlertEvaluator alertEvaluator = mock(AlertEvaluator.class);
    private final RelayProperties properties = new RelayProperties();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC);
    private final Map<String, CalibrationExperimentEntity> stored = new LinkedHashMap<>();
    private CalibrationExperimentService service;

    @BeforeEach
    void setUp() {
        properties.getCalibration().getExperiment().setDefaultMinSamples(5);
        when(repository.saveAndFlush(any())).thenAnswer(invocation -> save(invocation.getArgument(0)));
        when(repository.save(any())).thenAnswer(invocation -> save(invocation.getArgument(0)));
        when(repository.findById(anyString())).thenAnswer(invocation ->
                Optional.ofNullable(stored.get(invocation.getArgument(0))));
        when(repository.findByActiveSlot("ACTIVE")).thenAnswer(invocation -> stored.values().stream()
                .filter(entity -> "ACTIVE".equals(entity.getActiveSlot()))
                .findFirst());
        when(alertEvaluator.statuses()).thenReturn(List.of());
        when(observationService.metrics(anyString()))
                .thenReturn(new CalibrationExperimentMetrics(null, null, null));
        service = new CalibrationExperimentService(repository, observationService, ruleService,
                alertEvaluator, properties, clock);
    }

    @Test
    void startsCanaryAndSnapshotsCurrentSchedulingRule() {
        when(ruleService.getFresh("traffic_performance")).thenReturn(config(1.0D, null, 0, false, null));

        CalibrationExperimentReport report = service.start(canarySpec(), "admin");

        assertThat(report.mode()).isEqualTo(MODE_CANARY);
        assertThat(report.status()).isEqualTo("RUNNING");
        assertThat(report.canaryActive()).isTrue();
        assertThat(report.targetRule()).isEqualTo("traffic_performance");
        assertThat(report.baselineValue()).isEqualTo("1.0000");
        assertThat(report.candidateValue()).isEqualTo("1.5000");
        assertThat(report.canaryPercent()).isEqualTo(10);
        assertThat(report.endsAt()).isEqualTo(LocalDateTime.now(clock).plusMinutes(60));
        ArgumentCaptor<SchedulingRuleSpec> spec = ArgumentCaptor.forClass(SchedulingRuleSpec.class);
        verify(ruleService).upsert(eq("traffic_performance"), spec.capture());
        assertThat(spec.getValue().baseWeight()).isEqualTo(1.0D);
        assertThat(spec.getValue().canaryWeight()).isEqualTo(1.5D);
        assertThat(spec.getValue().canaryPercent()).isEqualTo(10);
        assertThat(spec.getValue().description()).isEqualTo("calibration experiment " + report.id());
    }

    @Test
    void rejectsCanaryWhenAlertActiveOrExistingCanaryPresent() {
        when(alertEvaluator.statuses()).thenReturn(List.of(
                new AlertEvaluator.AlertStatus("upstream_error_rate", true, 0.2D, 0.05D, 2, 10, 10, 1L)));
        assertConflict(() -> service.start(canarySpec(), "admin"), "激活告警");
        verify(ruleService, never()).upsert(anyString(), any());

        when(alertEvaluator.statuses()).thenReturn(List.of());
        when(ruleService.getFresh("traffic_performance"))
                .thenReturn(config(1.0D, 1.2D, 5, true, "existing"));
        assertConflict(() -> service.start(canarySpec(), "admin"), "已有灰度");
    }

    @Test
    void startsObservationWithoutChangingSchedulingRule() {
        CalibrationExperimentSpec spec = new CalibrationExperimentSpec(
                MODE_OBSERVATION, "relay.alert.minimum-samples", 20.0D, 10, 30, 5, "observe");

        CalibrationExperimentReport report = service.start(spec, "admin");

        assertThat(report.mode()).isEqualTo(MODE_OBSERVATION);
        assertThat(report.canaryActive()).isFalse();
        assertThat(report.canaryPercent()).isZero();
        assertThat(report.targetRule()).isNull();
        verifyNoInteractions(ruleService);
    }

    @Test
    void completesAfterDurationAndRestoresPreviousRule() {
        CalibrationExperimentReport started = startCanary();
        CalibrationExperimentEntity entity = stored.get(started.id());
        entity.setEndsAt(LocalDateTime.now(clock).minusSeconds(1));
        stubAppliedRule(entity);
        when(observationService.metrics(started.id())).thenReturn(new CalibrationExperimentMetrics(
                variant("CONTROL", 5, 5, 0, 0, 500),
                variant("TREATMENT", 5, 5, 0, 0, 600),
                null));

        CalibrationExperimentEvaluation evaluation = service.evaluate(started.id());

        assertThat(evaluation.changed()).isTrue();
        assertThat(evaluation.transitionAction()).isEqualTo("complete");
        assertThat(evaluation.report().status()).isEqualTo("COMPLETED");
        assertThat(evaluation.report().outcome()).isEqualTo("candidate_eligible_for_review");
        verify(ruleService).reset("traffic_performance");
    }

    @Test
    void rollsBackImmediatelyWhenTreatmentBreachesGuardrail() {
        CalibrationExperimentReport started = startCanary();
        CalibrationExperimentEntity entity = stored.get(started.id());
        stubAppliedRule(entity);
        when(observationService.metrics(started.id())).thenReturn(new CalibrationExperimentMetrics(
                variant("CONTROL", 5, 5, 0, 0, 500),
                variant("TREATMENT", 5, 4, 1, 0, 500),
                null));

        CalibrationExperimentEvaluation evaluation = service.evaluate(started.id());

        assertThat(evaluation.transitionAction()).isEqualTo("rollback");
        assertThat(evaluation.report().status()).isEqualTo("ROLLED_BACK");
        assertThat(evaluation.report().outcome()).isEqualTo("guardrail_breach");
        assertThat(evaluation.report().decisionReason()).contains("treatment_failure_rate_guardrail");
        verify(ruleService).reset("traffic_performance");
    }

    @Test
    void marksInconclusiveWhenDurationEndsBeforeMinimumSamples() {
        CalibrationExperimentReport started = startCanary();
        CalibrationExperimentEntity entity = stored.get(started.id());
        entity.setEndsAt(LocalDateTime.now(clock).minusSeconds(1));
        stubAppliedRule(entity);
        when(observationService.metrics(started.id())).thenReturn(new CalibrationExperimentMetrics(
                variant("CONTROL", 2, 2, 0, 0, 200),
                variant("TREATMENT", 2, 2, 0, 0, 200),
                null));

        CalibrationExperimentEvaluation evaluation = service.evaluate(started.id());

        assertThat(evaluation.report().status()).isEqualTo("COMPLETED");
        assertThat(evaluation.report().outcome()).isEqualTo("inconclusive_insufficient_samples");
        assertThat(evaluation.report().decisionReason()).isEqualTo("duration_elapsed_before_min_samples");
        verify(ruleService).reset("traffic_performance");
    }

    @Test
    void detectsExternalRuleChangeWithoutOverwritingIt() {
        CalibrationExperimentReport started = startCanary();
        clearInvocations(ruleService);
        CalibrationExperimentEntity entity = stored.get(started.id());
        entity.setEndsAt(LocalDateTime.now(clock).minusSeconds(1));
        when(ruleService.getFresh("traffic_performance"))
                .thenReturn(config(1.0D, 1.5D, 10, true, "external edit"));
        when(observationService.metrics(started.id())).thenReturn(new CalibrationExperimentMetrics(
                variant("CONTROL", 5, 5, 0, 0, 500),
                variant("TREATMENT", 5, 5, 0, 0, 500),
                null));

        CalibrationExperimentEvaluation evaluation = service.evaluate(started.id());

        assertThat(evaluation.transitionAction()).isEqualTo("rule_drift_detected");
        assertThat(evaluation.report().status()).isEqualTo("FAILED");
        assertThat(evaluation.report().outcome()).isEqualTo("rule_drift_detected");
        verify(ruleService, never()).reset(anyString());
        verify(ruleService, never()).upsert(anyString(), any());
    }

    @Test
    void cancelsManuallyAndRestoresSnapshot() {
        CalibrationExperimentReport started = startCanary();
        CalibrationExperimentEntity entity = stored.get(started.id());
        stubAppliedRule(entity);

        CalibrationExperimentReport stopped = service.stop(started.id(), "operator stop");

        assertThat(stopped.status()).isEqualTo("CANCELLED");
        assertThat(stopped.outcome()).isEqualTo("manual_cancelled");
        assertThat(stopped.decisionReason()).isEqualTo("operator stop");
        verify(ruleService).reset("traffic_performance");
    }

    @Test
    void promotesOnlyEligibleCompletedCanaryToBaseWeight() {
        CalibrationExperimentReport started = startCanary();
        clearInvocations(ruleService);
        CalibrationExperimentEntity entity = stored.get(started.id());
        entity.setStatus("COMPLETED");
        entity.setOutcome("candidate_eligible_for_review");
        entity.setActiveSlot(null);

        CalibrationExperimentReport promoted = service.promote(started.id());

        assertThat(promoted.status()).isEqualTo("PROMOTED");
        assertThat(promoted.outcome()).isEqualTo("candidate_promoted");
        ArgumentCaptor<SchedulingRuleSpec> spec = ArgumentCaptor.forClass(SchedulingRuleSpec.class);
        verify(ruleService).upsert(eq("traffic_performance"), spec.capture());
        assertThat(spec.getValue().baseWeight()).isEqualTo(1.5D);
        assertThat(spec.getValue().canaryWeight()).isNull();
        assertThat(spec.getValue().canaryPercent()).isZero();
        assertThat(spec.getValue().description()).startsWith("promoted calibration experiment ");

        CalibrationExperimentEntity blocked = new CalibrationExperimentEntity();
        blocked.setId("blocked");
        blocked.setMode(MODE_CANARY);
        blocked.setStatus("ROLLED_BACK");
        blocked.setOutcome("guardrail_breach");
        stored.put(blocked.getId(), blocked);
        assertConflict(() -> service.promote("blocked"), "仅已安全完成");
    }

    @Test
    void observationGuardrailRollsBackWithoutRuleMutation() {
        CalibrationExperimentSpec spec = new CalibrationExperimentSpec(
                MODE_OBSERVATION, "relay.alert.minimum-samples", 20.0D, null, 60, 5, null);
        CalibrationExperimentReport started = service.start(spec, "admin");
        when(observationService.metrics(started.id())).thenReturn(new CalibrationExperimentMetrics(
                null, null, variant("OBSERVATION", 5, 3, 2, 0, 500)));

        CalibrationExperimentEvaluation evaluation = service.evaluate(started.id());

        assertThat(evaluation.transitionAction()).isEqualTo("rollback");
        assertThat(evaluation.report().status()).isEqualTo("ROLLED_BACK");
        assertThat(evaluation.report().decisionReason()).contains("observation_failure_rate_guardrail");
        verifyNoInteractions(ruleService);
    }

    @Test
    void completesEarlyWhenMinimumSamplesStopConditionIsEnabled() {
        when(ruleService.getFresh("traffic_performance"))
                .thenReturn(config(1.0D, null, 0, false, null));
        CalibrationExperimentSpec spec = new CalibrationExperimentSpec(
                MODE_CANARY, "scheduling.traffic_performance.weight", 1.5D, 10, 60, 5,
                "early stop", true, true, null, null, null, null, null);
        CalibrationExperimentReport started = service.start(spec, "admin");
        CalibrationExperimentEntity entity = stored.get(started.id());
        stubAppliedRule(entity);
        when(observationService.metrics(started.id())).thenReturn(new CalibrationExperimentMetrics(
                variant("CONTROL", 5, 5, 0, 0, 500),
                variant("TREATMENT", 5, 5, 0, 0, 600), null));

        CalibrationExperimentEvaluation evaluation = service.evaluate(started.id());

        assertThat(evaluation.changed()).isTrue();
        assertThat(evaluation.report().status()).isEqualTo("COMPLETED");
        assertThat(evaluation.report().outcome()).isEqualTo("candidate_eligible_for_review");
        assertThat(evaluation.report().decisionReason()).isEqualTo("target_samples_reached");
        assertThat(evaluation.report().stopWhenMinSamplesReached()).isTrue();
        verify(ruleService).reset("traffic_performance");
    }

    @Test
    void honorsPerExperimentGuardrailOverridesAndAlertOptOut() {
        when(ruleService.getFresh("traffic_performance"))
                .thenReturn(config(1.0D, null, 0, false, null));
        CalibrationExperimentSpec spec = new CalibrationExperimentSpec(
                MODE_CANARY, "scheduling.traffic_performance.weight", 1.5D, 10, 60, 5,
                "relaxed", false, false, 0.30D, 0.10D, 0.30D, 0.20D, 2.0D);
        CalibrationExperimentReport started = service.start(spec, "admin");
        CalibrationExperimentEntity entity = stored.get(started.id());
        stubAppliedRule(entity);
        when(alertEvaluator.statuses()).thenReturn(List.of(
                new AlertEvaluator.AlertStatus("upstream_error_rate", true, 0.2D, 0.05D, 2, 10, 10, 1L)));
        when(observationService.metrics(started.id())).thenReturn(new CalibrationExperimentMetrics(
                variant("CONTROL", 5, 5, 0, 0, 500),
                variant("TREATMENT", 5, 4, 1, 0, 900), null));

        CalibrationExperimentEvaluation evaluation = service.evaluate(started.id());

        assertThat(evaluation.changed()).isFalse();
        assertThat(evaluation.report().status()).isEqualTo("RUNNING");
        assertThat(evaluation.report().stopOnActiveAlert()).isFalse();
        assertThat(evaluation.report().guardrails().maxAbsoluteFailureRate()).isEqualTo(0.30D);
        assertThat(evaluation.report().guardrails().maxLatencyIncreaseRatio()).isEqualTo(2.0D);
    }

    @Test
    void rollsBackWhenPerExperimentOverrideIsTighterThanTreatmentFailure() {
        when(ruleService.getFresh("traffic_performance"))
                .thenReturn(config(1.0D, null, 0, false, null));
        CalibrationExperimentSpec spec = new CalibrationExperimentSpec(
                MODE_CANARY, "scheduling.traffic_performance.weight", 1.5D, 10, 60, 5,
                "strict", null, null, null, null, 0.10D, null, null);
        CalibrationExperimentReport started = service.start(spec, "admin");
        CalibrationExperimentEntity entity = stored.get(started.id());
        stubAppliedRule(entity);
        when(observationService.metrics(started.id())).thenReturn(new CalibrationExperimentMetrics(
                variant("CONTROL", 5, 5, 0, 0, 500),
                variant("TREATMENT", 5, 4, 1, 0, 500), null));

        CalibrationExperimentEvaluation evaluation = service.evaluate(started.id());

        assertThat(evaluation.report().status()).isEqualTo("ROLLED_BACK");
        assertThat(evaluation.report().decisionReason()).contains("treatment_failure_rate_guardrail");
    }

    @Test
    void rejectsInvalidPerExperimentGuardrailThreshold() {
        CalibrationExperimentSpec spec = new CalibrationExperimentSpec(
                MODE_CANARY, "scheduling.traffic_performance.weight", 1.5D, 10, 60, 5,
                "invalid", null, null, null, null, 1.5D, null, null);

        assertThatThrownBy(() -> service.start(spec, "admin"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("maxAbsoluteFailureRate")
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(400));
    }

    private void stubAppliedRule(CalibrationExperimentEntity entity) {
        when(ruleService.getFresh(entity.getTargetRule())).thenReturn(config(
                entity.getAppliedBaseWeight(), entity.getAppliedCanaryWeight(),
                entity.getAppliedCanaryPercent(), true, "calibration experiment " + entity.getId()));
    }

    private CalibrationExperimentReport startCanary() {
        when(ruleService.getFresh("traffic_performance"))
                .thenReturn(config(1.0D, null, 0, false, null));
        return service.start(canarySpec(), "admin");
    }

    private CalibrationExperimentSpec canarySpec() {
        return new CalibrationExperimentSpec(MODE_CANARY, "scheduling.traffic_performance.weight",
                1.5D, 10, 60, 5, "trial");
    }

    private SchedulingRuleConfiguration config(double base, Double canary, int percent,
                                               boolean overridden, String description) {
        return new SchedulingRuleConfiguration("traffic_performance", 1.0D, base, canary, percent,
                true, overridden, description, null, null);
    }

    private CalibrationExperimentMetrics.VariantMetrics variant(String name, long attempts, long successes,
                                                                long failures, long rateLimited, long latencyTotal) {
        return CalibrationExperimentMetrics.VariantMetrics.from(
                name, attempts, successes, failures, rateLimited, latencyTotal);
    }

    private CalibrationExperimentEntity save(CalibrationExperimentEntity entity) {
        stored.put(entity.getId(), entity);
        return entity;
    }

    private void assertConflict(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String message) {
        assertThatThrownBy(action)
                .isInstanceOf(ApiException.class)
                .hasMessageContaining(message)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(409));
    }
}
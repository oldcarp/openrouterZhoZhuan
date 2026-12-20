package com.openrouter.relay.calibration;

import com.openrouter.relay.scheduler.rule.SchedulingRuleService;
import com.openrouter.relay.scheduler.strategy.RequestType;
import com.openrouter.relay.scheduler.strategy.ResolvedScoringRule;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CalibrationExperimentAssignmentServiceTest {

    private final CalibrationExperimentRepository repository = mock(CalibrationExperimentRepository.class);
    private final SchedulingRuleService ruleService = mock(SchedulingRuleService.class);
    private final CalibrationExperimentAssignmentService service =
            new CalibrationExperimentAssignmentService(repository, ruleService);

    @Test
    void mapsStableSchedulingCanaryResultToControlOrTreatment() {
        CalibrationExperimentEntity experiment = experiment(CalibrationExperimentConstants.MODE_CANARY);
        when(repository.findByActiveSlot("ACTIVE")).thenReturn(Optional.of(experiment));
        when(ruleService.resolve(eq("traffic_performance"), anyDouble(), any()))
                .thenReturn(new ResolvedScoringRule(true, 1.0D, 1.5D, 1.5D, true));

        CalibrationExperimentAssignmentService.Assignment treatment = service
                .assign("key-1", "text", RequestType.STANDARD).orElseThrow();
        assertThat(treatment).isEqualTo(new CalibrationExperimentAssigner.Assignment(
                "exp-1", CalibrationExperimentConstants.VARIANT_TREATMENT));

        when(ruleService.resolve(eq("traffic_performance"), anyDouble(), any()))
                .thenReturn(new ResolvedScoringRule(true, 1.0D, 1.5D, 1.0D, false));
        CalibrationExperimentAssignmentService.Assignment control = service
                .assign("key-2", "text", RequestType.STANDARD).orElseThrow();
        assertThat(control.variant()).isEqualTo(CalibrationExperimentConstants.VARIANT_CONTROL);
    }

    @Test
    void observationIncludesAllAutoRoutedRequestsWithoutResolvingCanary() {
        CalibrationExperimentEntity experiment = experiment(CalibrationExperimentConstants.MODE_OBSERVATION);
        when(repository.findByActiveSlot("ACTIVE")).thenReturn(Optional.of(experiment));

        CalibrationExperimentAssignmentService.Assignment assignment = service
                .assign("key-1", "text", RequestType.TOOL_CALL).orElseThrow();

        assertThat(assignment.variant()).isEqualTo(CalibrationExperimentConstants.VARIANT_OBSERVATION);
        verify(ruleService, never()).resolve(any(), anyDouble(), any());
    }

    @Test
    void returnsEmptyWithoutActiveExperimentOrOnAssignmentFailure() {
        when(repository.findByActiveSlot("ACTIVE")).thenReturn(Optional.empty());
        assertThat(service.assign("key-1", "text", RequestType.STANDARD)).isEmpty();

        CalibrationExperimentEntity experiment = experiment(CalibrationExperimentConstants.MODE_CANARY);
        when(repository.findByActiveSlot("ACTIVE")).thenReturn(Optional.of(experiment));
        when(ruleService.resolve(any(), anyDouble(), any())).thenThrow(new IllegalStateException("db unavailable"));
        assertThat(service.assign("key-1", "text", RequestType.STANDARD)).isEmpty();
    }

    private CalibrationExperimentEntity experiment(String mode) {
        CalibrationExperimentEntity entity = new CalibrationExperimentEntity();
        entity.setId("exp-1");
        entity.setMode(mode);
        entity.setTargetRule("traffic_performance");
        entity.setStatus(CalibrationExperimentConstants.STATUS_RUNNING);
        entity.setActiveSlot(CalibrationExperimentConstants.ACTIVE_SLOT);
        return entity;
    }
}
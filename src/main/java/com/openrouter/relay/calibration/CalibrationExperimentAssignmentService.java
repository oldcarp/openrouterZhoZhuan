package com.openrouter.relay.calibration;

import com.openrouter.relay.scheduler.rule.SchedulingRuleService;
import com.openrouter.relay.scheduler.strategy.RequestType;
import com.openrouter.relay.scheduler.strategy.ResolvedScoringRule;
import com.openrouter.relay.scheduler.strategy.SchedulingContext;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class CalibrationExperimentAssignmentService implements CalibrationExperimentAssigner {

    private final CalibrationExperimentRepository repository;
    private final SchedulingRuleService ruleService;

    public CalibrationExperimentAssignmentService(CalibrationExperimentRepository repository,
                                                  SchedulingRuleService ruleService) {
        this.repository = repository;
        this.ruleService = ruleService;
    }

    @Override
    public Optional<Assignment> assign(String apiKeyId, String pool, RequestType requestType) {
        try {
            Optional<CalibrationExperimentEntity> active =
                    repository.findByActiveSlot(CalibrationExperimentConstants.ACTIVE_SLOT);
            if (active.isEmpty()) {
                return Optional.empty();
            }
            CalibrationExperimentEntity experiment = active.get();
            if (CalibrationExperimentConstants.MODE_OBSERVATION.equals(experiment.getMode())) {
                return Optional.of(new Assignment(experiment.getId(),
                        CalibrationExperimentConstants.VARIANT_OBSERVATION));
            }
            SchedulingContext context = new SchedulingContext(
                    pool, apiKeyId, 0, 0, 1.0D, 1,
                    requestType == null ? RequestType.STANDARD : requestType);
            ResolvedScoringRule resolved = ruleService.resolve(
                    experiment.getTargetRule(), 0.0D, context);
            String variant = resolved != null && resolved.canaryApplied()
                    ? CalibrationExperimentConstants.VARIANT_TREATMENT
                    : CalibrationExperimentConstants.VARIANT_CONTROL;
            return Optional.of(new Assignment(experiment.getId(), variant));
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
    }
}
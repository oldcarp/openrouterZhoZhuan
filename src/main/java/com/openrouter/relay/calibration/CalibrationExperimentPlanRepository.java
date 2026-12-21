package com.openrouter.relay.calibration;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface CalibrationExperimentPlanRepository
        extends JpaRepository<CalibrationExperimentPlanEntity, String> {

    List<CalibrationExperimentPlanEntity> findByStatusAndEnabledTrueAndScheduledAtLessThanEqualOrderByScheduledAtAsc(
            String status, LocalDateTime now);

    List<CalibrationExperimentPlanEntity> findAllByOrderByCreatedAtDesc();

    List<CalibrationExperimentPlanEntity> findByStatus(String status);

    Optional<CalibrationExperimentPlanEntity> findByExperimentId(String experimentId);
}

package com.openrouter.relay.calibration;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CalibrationExperimentRepository extends JpaRepository<CalibrationExperimentEntity, String> {

    Optional<CalibrationExperimentEntity> findByActiveSlot(String activeSlot);

    List<CalibrationExperimentEntity> findAllByOrderByStartedAtDesc();
}
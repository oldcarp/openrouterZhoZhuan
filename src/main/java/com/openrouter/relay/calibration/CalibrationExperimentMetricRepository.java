package com.openrouter.relay.calibration;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CalibrationExperimentMetricRepository
        extends JpaRepository<CalibrationExperimentMetricEntity, String> {

    List<CalibrationExperimentMetricEntity> findByExperimentId(String experimentId);
}
package com.openrouter.relay.calibration;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "calibration_experiment_metrics_daily",
        uniqueConstraints = @UniqueConstraint(name = "ux_calibration_experiment_metric_day",
                columnNames = {"experiment_id", "variant", "date"}),
        indexes = {
                @Index(name = "idx_calibration_experiment_metric_exp", columnList = "experiment_id"),
                @Index(name = "idx_calibration_experiment_metric_date", columnList = "date")
        })
public class CalibrationExperimentMetricEntity {

    @Id
    @Column(length = 256)
    private String id;

    @Column(name = "experiment_id", nullable = false, length = 64)
    private String experimentId;

    @Column(nullable = false, length = 32)
    private String variant;

    @Column(nullable = false)
    private LocalDate date;

    @Column(nullable = false)
    private long attempts;

    @Column(nullable = false)
    private long successes;

    @Column(nullable = false)
    private long failures;

    @Column(name = "rate_limited", nullable = false)
    private long rateLimited;

    @Column(name = "total_latency_millis", nullable = false)
    private long totalLatencyMillis;

    @Column(name = "last_updated_at", nullable = false)
    private LocalDateTime lastUpdatedAt;
}
package com.openrouter.relay.calibration;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "calibration_experiment_plans", indexes = {
        @Index(name = "idx_calibration_plan_due", columnList = "status,enabled,scheduled_at"),
        @Index(name = "idx_calibration_plan_experiment", columnList = "experiment_id")
})
public class CalibrationExperimentPlanEntity {

    @Id
    @Column(length = 64)
    private String id;

    @Version
    private long version;

    @Column(nullable = false, length = 32)
    private String mode;

    @Column(nullable = false, length = 128)
    private String parameter;

    @Column(name = "candidate_value", nullable = false, length = 64)
    private String candidateValue;

    @Column(name = "canary_percent", nullable = false)
    private int canaryPercent;

    @Column(name = "duration_minutes", nullable = false)
    private int durationMinutes;

    @Column(name = "min_samples", nullable = false)
    private int minSamples;

    @Column(nullable = false, length = 512)
    private String notes;

    @Column(name = "stop_on_active_alert", nullable = false)
    private boolean stopOnActiveAlert;

    @Column(name = "stop_when_min_samples_reached", nullable = false)
    private boolean stopWhenMinSamplesReached;

    @Column(name = "max_failure_rate_increase")
    private Double maxFailureRateIncrease;

    @Column(name = "max_rate_limit_rate_increase")
    private Double maxRateLimitRateIncrease;

    @Column(name = "max_absolute_failure_rate")
    private Double maxAbsoluteFailureRate;

    @Column(name = "max_absolute_rate_limit_rate")
    private Double maxAbsoluteRateLimitRate;

    @Column(name = "max_latency_increase_ratio")
    private Double maxLatencyIncreaseRatio;

    @Column(name = "scheduled_at", nullable = false)
    private LocalDateTime scheduledAt;

    @Column(nullable = false)
    private boolean enabled;

    @Column(nullable = false, length = 32)
    private String status;

    @Column(name = "experiment_id", length = 64)
    private String experimentId;

    @Column(name = "last_error", length = 512)
    private String lastError;

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "ended_at")
    private LocalDateTime endedAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}

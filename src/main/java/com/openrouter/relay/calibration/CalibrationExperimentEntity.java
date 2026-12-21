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
@Table(name = "calibration_experiments", indexes = {
        @Index(name = "idx_calibration_experiments_status", columnList = "status"),
        @Index(name = "idx_calibration_experiments_started_at", columnList = "started_at")
})
public class CalibrationExperimentEntity {

    @Id
    @Column(length = 64)
    private String id;

    @Version
    private long version;

    @Column(nullable = false, length = 32)
    private String mode;

    @Column(nullable = false, length = 128)
    private String parameter;

    @Column(name = "target_rule", length = 64)
    private String targetRule;

    @Column(name = "baseline_value", length = 64)
    private String baselineValue;

    @Column(name = "candidate_value", nullable = false, length = 64)
    private String candidateValue;

    @Column(name = "canary_percent", nullable = false)
    private int canaryPercent;

    @Column(name = "duration_minutes", nullable = false)
    private int durationMinutes;

    @Column(name = "min_samples", nullable = false)
    private int minSamples;

    @Column(name = "plan_id", length = 64)
    private String planId;

    @Column(name = "stop_on_active_alert")
    private Boolean stopOnActiveAlert;

    @Column(name = "stop_when_min_samples_reached")
    private Boolean stopWhenMinSamplesReached;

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

    @Column(nullable = false, length = 32)
    private String status;

    @Column(length = 64)
    private String outcome;

    @Column(name = "decision_reason", length = 512)
    private String decisionReason;

    @Column(name = "active_slot", unique = true, length = 16)
    private String activeSlot;

    @Column(name = "previous_overridden", nullable = false)
    private boolean previousOverridden;

    @Column(name = "previous_base_weight")
    private Double previousBaseWeight;

    @Column(name = "previous_canary_weight")
    private Double previousCanaryWeight;

    @Column(name = "previous_canary_percent")
    private Integer previousCanaryPercent;

    @Column(name = "previous_enabled")
    private Boolean previousEnabled;

    @Column(name = "previous_description", length = 255)
    private String previousDescription;

    @Column(name = "applied_base_weight")
    private Double appliedBaseWeight;

    @Column(name = "applied_canary_weight")
    private Double appliedCanaryWeight;

    @Column(name = "applied_canary_percent")
    private Integer appliedCanaryPercent;

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(nullable = false, length = 512)
    private String notes;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "ends_at", nullable = false)
    private LocalDateTime endsAt;

    @Column(name = "ended_at")
    private LocalDateTime endedAt;

    @Column(name = "promoted_at")
    private LocalDateTime promotedAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
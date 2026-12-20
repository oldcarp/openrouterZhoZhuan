package com.openrouter.relay.scheduler.rule;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "relay_scheduling_rules",
        indexes = @Index(name = "idx_relay_scheduling_rules_enabled", columnList = "enabled"))
public class SchedulingRuleEntity {

    @Id
    @Column(length = 64)
    private String name;

    @Column(name = "base_weight", nullable = false)
    private double baseWeight;

    @Column(name = "canary_weight")
    private Double canaryWeight;

    @Column(name = "canary_percent", nullable = false)
    private int canaryPercent;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(length = 255)
    private String description;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
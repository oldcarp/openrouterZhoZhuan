package com.openrouter.relay.policy;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "relay_policies",
        uniqueConstraints = @UniqueConstraint(name = "ux_relay_policies_scope",
                columnNames = {"scope_type", "scope_id"}),
        indexes = @Index(name = "idx_relay_policies_scope", columnList = "scope_type,scope_id"))
public class RelayPolicyEntity {

    @Id
    @Column(length = 191)
    private String id;

    @Enumerated(EnumType.STRING)
    @Column(name = "scope_type", nullable = false, length = 16)
    private PolicyScope scopeType;

    @Column(name = "scope_id", nullable = false, length = 128)
    private String scopeId;

    @Column(name = "daily_token_limit")
    private Integer dailyTokenLimit;

    @Column(name = "request_window_limit")
    private Integer requestWindowLimit;

    @Column(name = "scheduling_priority_limit")
    private Integer schedulingPriorityLimit;

    @Column(name = "scheduling_weight")
    private Double schedulingWeight;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
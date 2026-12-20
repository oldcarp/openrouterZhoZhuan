package com.openrouter.relay.operations;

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
@Table(name = "operational_metrics_daily",
        uniqueConstraints = @UniqueConstraint(name = "ux_operational_metrics_date", columnNames = "date"),
        indexes = @Index(name = "idx_operational_metrics_date", columnList = "date"))
public class OperationalMetricsDailyEntity {

    @Id
    @Column(length = 128)
    private String id;

    @Column(name = "date", nullable = false)
    private LocalDate date;

    @Column(name = "entry_requests", nullable = false)
    private long entryRequests;

    @Column(name = "rate_limited", nullable = false)
    private long rateLimited;

    @Column(name = "queue_rejected", nullable = false)
    private long queueRejected;

    @Column(name = "chat_requests", nullable = false)
    private long chatRequests;

    @Column(name = "chat_failures", nullable = false)
    private long chatFailures;

    @Column(name = "upstream_attempts", nullable = false)
    private long upstreamAttempts;

    @Column(name = "upstream_failures", nullable = false)
    private long upstreamFailures;

    @Column(name = "switches", nullable = false)
    private long switches;

    @Column(name = "cooldowns", nullable = false)
    private long cooldowns;

    @Column(name = "backoffs", nullable = false)
    private long backoffs;

    @Column(name = "last_updated_at", nullable = false)
    private LocalDateTime lastUpdatedAt;
}
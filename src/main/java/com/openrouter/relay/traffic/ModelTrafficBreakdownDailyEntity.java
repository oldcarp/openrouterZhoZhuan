package com.openrouter.relay.traffic;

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
@Table(name = "model_traffic_breakdown_daily",
        uniqueConstraints = @UniqueConstraint(name = "ux_model_traffic_breakdown_dimension",
                columnNames = {"model_id", "pool", "request_type", "date"}),
        indexes = {
                @Index(name = "idx_traffic_breakdown_date", columnList = "date"),
                @Index(name = "idx_traffic_breakdown_dimension", columnList = "pool,request_type,date")
        })
public class ModelTrafficBreakdownDailyEntity {

    @Id
    @Column(length = 256)
    private String id;

    @Column(name = "model_id", nullable = false, length = 128)
    private String modelId;

    @Column(nullable = false, length = 32)
    private String pool;

    @Column(name = "request_type", nullable = false, length = 32)
    private String requestType;

    @Column(name = "date", nullable = false)
    private LocalDate date;

    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private int successes;

    @Column(nullable = false)
    private int failures;

    @Column(name = "rate_limited", nullable = false)
    private int rateLimited;

    @Column(name = "region_blocked", nullable = false)
    private int regionBlocked;

    @Column(nullable = false)
    private int timeouts;

    @Column(name = "total_latency_millis", nullable = false)
    private long totalLatencyMillis;

    @Column(name = "max_latency_millis", nullable = false)
    private long maxLatencyMillis;

    @Column(name = "last_updated_at", nullable = false)
    private LocalDateTime lastUpdatedAt;
}
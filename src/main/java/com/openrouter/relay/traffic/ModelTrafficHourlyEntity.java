package com.openrouter.relay.traffic;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
@Table(name = "model_traffic_hourly",
        uniqueConstraints = @UniqueConstraint(name = "ux_model_traffic_hourly_dimension",
                columnNames = {"model_id", "pool", "request_type", "hour_start"}),
        indexes = {
                @Index(name = "idx_traffic_hourly_hour", columnList = "hour_start"),
                @Index(name = "idx_traffic_hourly_model", columnList = "model_id,hour_start")
        })
public class ModelTrafficHourlyEntity {

    @Id
    @Column(length = 256)
    private String id;

    @Column(name = "model_id", nullable = false, length = 128)
    private String modelId;

    @Column(nullable = false, length = 32)
    private String pool;

    @Column(name = "request_type", nullable = false, length = 32)
    private String requestType;

    @Column(name = "hour_start", nullable = false)
    private LocalDateTime hourStart;

    @Column(nullable = false)
    private long attempts;

    @Column(nullable = false)
    private long successes;

    @Column(nullable = false)
    private long failures;

    @Column(name = "rate_limited", nullable = false)
    private long rateLimited;

    @Column(name = "region_blocked", nullable = false)
    private long regionBlocked;

    @Column(nullable = false)
    private long timeouts;

    @Column(name = "total_latency_millis", nullable = false)
    private long totalLatencyMillis;

    @Column(name = "max_latency_millis", nullable = false)
    private long maxLatencyMillis;

    @Column(name = "prompt_tokens")
    private Long promptTokens;

    @Column(name = "completion_tokens")
    private Long completionTokens;

    @Column(name = "total_tokens")
    private Long totalTokens;

    @Column(name = "usage_samples")
    private Long usageSamples;

    @Column(name = "total_cost_usd")
    private Double totalCostUsd;

    @Column(name = "latency_le_100")
    private Long latencyLe100;

    @Column(name = "latency_le_250")
    private Long latencyLe250;

    @Column(name = "latency_le_500")
    private Long latencyLe500;

    @Column(name = "latency_le_1000")
    private Long latencyLe1000;

    @Column(name = "latency_le_2000")
    private Long latencyLe2000;

    @Column(name = "latency_le_5000")
    private Long latencyLe5000;

    @Column(name = "latency_le_10000")
    private Long latencyLe10000;

    @Column(name = "latency_le_30000")
    private Long latencyLe30000;

    @Column(name = "latency_le_60000")
    private Long latencyLe60000;

    @Column(name = "latency_gt_60000")
    private Long latencyGt60000;

    @Column(name = "last_updated_at", nullable = false)
    private LocalDateTime lastUpdatedAt;
}
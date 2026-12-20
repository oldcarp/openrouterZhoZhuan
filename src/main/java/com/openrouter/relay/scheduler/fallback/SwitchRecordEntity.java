package com.openrouter.relay.scheduler.fallback;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "model_switches", indexes = {
        @Index(name = "idx_model_switches_time", columnList = "switch_time"),
        @Index(name = "idx_model_switches_session", columnList = "session_id"),
        @Index(name = "idx_model_switches_user", columnList = "user_id"),
        @Index(name = "idx_model_switches_api_key", columnList = "api_key_id"),
        @Index(name = "idx_model_switches_reason", columnList = "reason")
})
public class SwitchRecordEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "switch_time", nullable = false)
    private LocalDateTime switchTime;

    @Column(name = "session_id", length = 128)
    private String sessionId;

    @Column(name = "from_model", length = 128)
    private String fromModel;

    @Column(name = "to_model", length = 128)
    private String toModel;

    @Column(name = "reason", length = 64)
    private String reason;

    @Column(name = "status", length = 32)
    private String status;

    @Column(name = "user_id", length = 64)
    private String userId;

    @Column(name = "api_key_id", length = 64)
    private String apiKeyId;

    @Column(name = "upstream_status")
    private Integer upstreamStatus;

    @Column(name = "error_type", length = 64)
    private String errorType;

    @Column(name = "error_message", length = 512)
    private String errorMessage;

    @Column(name = "backoff_millis")
    private Long backoffMillis;

    @Column(name = "retry_count")
    private Long retryCount;
}
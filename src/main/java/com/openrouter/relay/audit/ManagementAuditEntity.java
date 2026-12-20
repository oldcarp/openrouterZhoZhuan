package com.openrouter.relay.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "management_audit", indexes = {
        @Index(name = "idx_management_audit_time", columnList = "created_at"),
        @Index(name = "idx_management_audit_actor", columnList = "actor_user_id"),
        @Index(name = "idx_management_audit_action", columnList = "action"),
        @Index(name = "idx_management_audit_target", columnList = "target_type,target_id")
})
public class ManagementAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "actor_user_id", length = 64)
    private String actorUserId;

    @Column(name = "actor_api_key_id", length = 64)
    private String actorApiKeyId;

    @Column(nullable = false, length = 64)
    private String action;

    @Column(name = "target_type", nullable = false, length = 32)
    private String targetType;

    @Column(name = "target_id", length = 128)
    private String targetId;

    @Lob
    @Column(name = "detail_json", columnDefinition = "TEXT")
    private String detailJson;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
package com.openrouter.relay.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
@Table(name = "archived_sessions", indexes = {
        @Index(name = "idx_archived_sessions_user_updated", columnList = "user_id,updated_at"),
        @Index(name = "idx_archived_sessions_expires", columnList = "expires_at"),
        @Index(name = "idx_archived_sessions_archived_at", columnList = "archived_at")
})
public class ArchivedSessionEntity {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "user_id", nullable = false, length = 64)
    private String userId;

    @Column(name = "api_key_id", length = 64)
    private String apiKeyId;

    @Column(length = 256)
    private String title;

    @Column(name = "current_model", nullable = false, length = 32)
    private String currentModel;

    @Lob
    @Column(name = "messages_json", columnDefinition = "TEXT")
    private String messagesJson;

    @Column(name = "message_count")
    private Integer messageCount;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "expires_at")
    private LocalDateTime expiresAt;

    @Column(name = "archived_at", nullable = false)
    private LocalDateTime archivedAt;
}

package com.openrouter.relay.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "sessions")
public class SessionEntity {

    @Id
    @Column(length = 64)
    private String id;

    @Column(nullable = false, length = 64)
    private String userId;

    @Column(length = 64)
    private String apiKeyId;

    @Column(length = 256)
    private String title;

    @Column(nullable = false, length = 32)
    private String currentModel;

    @Lob
    @Column(columnDefinition = "TEXT")
    private String messagesJson;

    @Column(length = 32)
    private String status = "active";

    private Integer messageCount = 0;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime expiresAt;
}

package com.openrouter.relay.api.dto;

import com.openrouter.relay.model.ArchivedSessionEntity;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class ArchivedSessionSummaryResponse {
    private final String id;
    private final String userId;
    private final String apiKeyId;
    private final String title;
    private final String currentModel;
    private final Integer messageCount;
    private final LocalDateTime createdAt;
    private final LocalDateTime updatedAt;
    private final LocalDateTime expiresAt;
    private final LocalDateTime archivedAt;

    public static ArchivedSessionSummaryResponse from(ArchivedSessionEntity entity) {
        return ArchivedSessionSummaryResponse.builder()
                .id(entity.getId())
                .userId(entity.getUserId())
                .apiKeyId(entity.getApiKeyId())
                .title(entity.getTitle())
                .currentModel(entity.getCurrentModel())
                .messageCount(entity.getMessageCount())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .expiresAt(entity.getExpiresAt())
                .archivedAt(entity.getArchivedAt())
                .build();
    }
}
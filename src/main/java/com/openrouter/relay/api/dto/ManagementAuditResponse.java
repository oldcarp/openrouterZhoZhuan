package com.openrouter.relay.api.dto;

import com.openrouter.relay.audit.ManagementAuditEntity;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

@Data
@Builder
public class ManagementAuditResponse {
    private final Long id;
    private final String actorUserId;
    private final String actorApiKeyId;
    private final String action;
    private final String targetType;
    private final String targetId;
    private final Map<String, Object> details;
    private final LocalDateTime createdAt;

    public static ManagementAuditResponse from(ManagementAuditEntity entity, Map<String, Object> details) {
        return ManagementAuditResponse.builder()
                .id(entity.getId())
                .actorUserId(entity.getActorUserId())
                .actorApiKeyId(entity.getActorApiKeyId())
                .action(entity.getAction())
                .targetType(entity.getTargetType())
                .targetId(entity.getTargetId())
                .details(details)
                .createdAt(entity.getCreatedAt())
                .build();
    }
}
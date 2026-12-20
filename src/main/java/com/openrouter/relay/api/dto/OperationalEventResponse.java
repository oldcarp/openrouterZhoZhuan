package com.openrouter.relay.api.dto;

import com.openrouter.relay.operations.OperationalEventEntity;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class OperationalEventResponse {
    private final Long id;
    private final String eventType;
    private final String status;
    private final String source;
    private final String detailsJson;
    private final LocalDateTime occurredAt;
    private final LocalDateTime recordedAt;

    public static OperationalEventResponse from(OperationalEventEntity entity) {
        return OperationalEventResponse.builder()
                .id(entity.getId())
                .eventType(entity.getEventType())
                .status(entity.getStatus())
                .source(entity.getSource())
                .detailsJson(entity.getDetailsJson())
                .occurredAt(entity.getOccurredAt())
                .recordedAt(entity.getRecordedAt())
                .build();
    }
}
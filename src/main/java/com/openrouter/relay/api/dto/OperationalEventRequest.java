package com.openrouter.relay.api.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

@Data
public class OperationalEventRequest {
    private String eventType;
    private String status;
    private String source;
    private LocalDateTime occurredAt;
    private Map<String, Object> details;
}
package com.openrouter.relay.api.dto;

import com.openrouter.relay.model.Message;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
public class SessionResponse {
    private final String id;
    private final String currentModel;
    private final String status;
    private final List<Message> messages;
    private final Integer messageCount;
    private final LocalDateTime updatedAt;
    private final LocalDateTime expiresAt;
}

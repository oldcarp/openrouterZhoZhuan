package com.openrouter.relay.api.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ArchivedSessionCleanupRequest {
    private LocalDateTime archivedBefore;
    private LocalDateTime expiredBefore;
    private Integer limit;
    private Boolean dryRun;
}
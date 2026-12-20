package com.openrouter.relay.api.dto;

import com.openrouter.relay.session.SessionArchiveService;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class ArchivedSessionCleanupResponse {
    private final int matched;
    private final int deleted;
    private final int skippedLocked;
    private final int skippedChanged;
    private final boolean dryRun;
    private final int limit;
    private final LocalDateTime archivedBefore;
    private final LocalDateTime expiredBefore;

    public static ArchivedSessionCleanupResponse from(SessionArchiveService.CleanupResult result) {
        return ArchivedSessionCleanupResponse.builder()
                .matched(result.matched())
                .deleted(result.deleted())
                .skippedLocked(result.skippedLocked())
                .skippedChanged(result.skippedChanged())
                .dryRun(result.dryRun())
                .limit(result.limit())
                .archivedBefore(result.archivedBefore())
                .expiredBefore(result.expiredBefore())
                .build();
    }
}
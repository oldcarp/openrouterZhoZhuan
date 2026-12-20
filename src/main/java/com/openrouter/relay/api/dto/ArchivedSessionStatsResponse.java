package com.openrouter.relay.api.dto;

import com.openrouter.relay.session.SessionArchiveService;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class ArchivedSessionStatsResponse {
    private final long activeSessions;
    private final long activeExpiredSessions;
    private final long archivedSessions;
    private final long archivedExpiredSessions;
    private final long archivedTotalMessages;
    private final LocalDateTime archivedOldestAt;
    private final LocalDateTime archivedNewestAt;
    private final LocalDateTime archivedEarliestExpiresAt;
    private final LocalDateTime archivedLatestExpiresAt;
    private final int archiveAfterDays;
    private final int retentionDays;

    public static ArchivedSessionStatsResponse from(SessionArchiveService.ArchiveStats stats) {
        return ArchivedSessionStatsResponse.builder()
                .activeSessions(stats.activeSessions())
                .activeExpiredSessions(stats.activeExpiredSessions())
                .archivedSessions(stats.archivedSessions())
                .archivedExpiredSessions(stats.archivedExpiredSessions())
                .archivedTotalMessages(stats.archivedTotalMessages())
                .archivedOldestAt(stats.archivedOldestAt())
                .archivedNewestAt(stats.archivedNewestAt())
                .archivedEarliestExpiresAt(stats.archivedEarliestExpiresAt())
                .archivedLatestExpiresAt(stats.archivedLatestExpiresAt())
                .archiveAfterDays(stats.archiveAfterDays())
                .retentionDays(stats.retentionDays())
                .build();
    }
}
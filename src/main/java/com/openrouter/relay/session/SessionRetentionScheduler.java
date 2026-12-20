package com.openrouter.relay.session;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.model.ArchivedSessionEntity;
import com.openrouter.relay.model.ArchivedSessionRepository;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class SessionRetentionScheduler {

    private static final String ACTIVE_STATUS = "active";

    private final SessionRepository sessionRepository;
    private final ArchivedSessionRepository archivedSessionRepository;
    private final RelayProperties properties;

    @Scheduled(fixedDelayString = "${relay.session.cleanup-interval-millis:3600000}",
            initialDelayString = "${relay.session.cleanup-initial-delay-millis:60000}")
    @Transactional
    public void maintainSessions() {
        LocalDateTime now = LocalDateTime.now();
        int expiredArchived = archivedSessionRepository.deleteByExpiresAtBefore(now);
        int expiredActive = sessionRepository.deleteByExpiresAtBefore(now);
        int archived = archiveInactiveSessions(now);
        if (expiredArchived > 0) {
            log.info("已清理过期归档会话 {} 个", expiredArchived);
        }
        if (expiredActive > 0) {
            log.info("已清理过期活跃会话 {} 个", expiredActive);
        }
        if (archived > 0) {
            log.info("已归档长期未活跃会话 {} 个", archived);
        }
    }

    private int archiveInactiveSessions(LocalDateTime now) {
        int archiveAfterDays = properties.getSession().getArchiveAfterDays();
        if (archiveAfterDays <= 0) {
            return 0;
        }
        int batchSize = Math.max(1, properties.getSession().getArchiveBatchSize());
        LocalDateTime cutoff = now.minusDays(archiveAfterDays);
        int total = 0;
        while (true) {
            List<SessionEntity> candidates = sessionRepository.findArchiveCandidates(
                    ACTIVE_STATUS, cutoff, now, PageRequest.of(0, batchSize));
            if (candidates.isEmpty()) {
                return total;
            }
            List<ArchivedSessionEntity> archived = new ArrayList<>();
            for (SessionEntity candidate : candidates) {
                int deleted = sessionRepository.deleteIfUnchanged(
                        candidate.getId(), ACTIVE_STATUS, candidate.getUpdatedAt());
                if (deleted > 0) {
                    archived.add(toArchived(candidate, now));
                }
            }
            if (!archived.isEmpty()) {
                archivedSessionRepository.saveAll(archived);
            }
            total += archived.size();
        }
    }

    private ArchivedSessionEntity toArchived(SessionEntity source, LocalDateTime archivedAt) {
        ArchivedSessionEntity target = new ArchivedSessionEntity();
        target.setId(source.getId());
        target.setUserId(source.getUserId());
        target.setApiKeyId(source.getApiKeyId());
        target.setTitle(source.getTitle());
        target.setCurrentModel(source.getCurrentModel());
        target.setMessagesJson(source.getMessagesJson());
        target.setMessageCount(source.getMessageCount());
        target.setCreatedAt(source.getCreatedAt());
        target.setUpdatedAt(source.getUpdatedAt());
        target.setExpiresAt(source.getExpiresAt());
        target.setArchivedAt(archivedAt);
        return target;
    }
}

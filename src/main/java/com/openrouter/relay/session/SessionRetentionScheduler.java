package com.openrouter.relay.session;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.coordination.DistributedJobGuard;
import com.openrouter.relay.coordination.LeaseLockManager;
import com.openrouter.relay.model.ArchivedSessionEntity;
import com.openrouter.relay.model.ArchivedSessionRepository;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Slf4j
@Component
public class SessionRetentionScheduler {

    private static final String ACTIVE_STATUS = "active";

    private final SessionRepository sessionRepository;
    private final ArchivedSessionRepository archivedSessionRepository;
    private final RelayProperties properties;
    private final DistributedJobGuard jobGuard;
    private final TransactionTemplate transactionTemplate;

    public SessionRetentionScheduler(SessionRepository sessionRepository,
                                     ArchivedSessionRepository archivedSessionRepository,
                                     RelayProperties properties) {
        this(sessionRepository, archivedSessionRepository, properties, null, null);
    }

    @Autowired
    public SessionRetentionScheduler(SessionRepository sessionRepository,
                                     ArchivedSessionRepository archivedSessionRepository,
                                     RelayProperties properties,
                                     DistributedJobGuard jobGuard,
                                     PlatformTransactionManager transactionManager) {
        this.sessionRepository = sessionRepository;
        this.archivedSessionRepository = archivedSessionRepository;
        this.properties = properties;
        this.jobGuard = jobGuard;
        this.transactionTemplate = transactionManager == null ? null : new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${relay.session.cleanup-interval-millis:3600000}",
            initialDelayString = "${relay.session.cleanup-initial-delay-millis:60000}")
    public void maintainSessions() {
        if (jobGuard == null || transactionTemplate == null) {
            runMaintenance();
            return;
        }
        Optional<LeaseLockManager.Lease> lease = jobGuard.tryAcquire("session-retention");
        if (lease.isEmpty()) {
            log.debug("其他实例正在维护会话，本实例跳过");
            return;
        }
        try (LeaseLockManager.Lease ignored = lease.get()) {
            transactionTemplate.executeWithoutResult(status -> runMaintenance());
        }
    }

    private void runMaintenance() {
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
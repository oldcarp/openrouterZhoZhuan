package com.openrouter.relay.session;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.coordination.LeaseLockManager;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ArchivedSessionEntity;
import com.openrouter.relay.model.ArchivedSessionRepository;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
public class SessionArchiveService {

    private static final String ACTIVE_STATUS = "active";
    private static final String ARCHIVED_STATUS = "archived";
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_CLEANUP_LIMIT = 1_000;

    private final SessionRepository sessionRepository;
    private final ArchivedSessionRepository archivedSessionRepository;
    private final ObjectMapper objectMapper;
    private final LeaseLockManager lockManager;
    private final TransactionTemplate transactionTemplate;
    private final RelayProperties properties;
    private final Duration leaseDuration;
    private final Duration waitTimeout;

    public SessionArchiveService(SessionRepository sessionRepository,
                                 ArchivedSessionRepository archivedSessionRepository,
                                 ObjectMapper objectMapper,
                                 LeaseLockManager lockManager,
                                 PlatformTransactionManager transactionManager,
                                 RelayProperties properties) {
        this.sessionRepository = sessionRepository;
        this.archivedSessionRepository = archivedSessionRepository;
        this.objectMapper = objectMapper;
        this.lockManager = lockManager;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.properties = properties;
        this.leaseDuration = Duration.ofMillis(properties.getCoordination().getLeaseMillis());
        this.waitTimeout = Duration.ofMillis(properties.getCoordination().getSessionWaitMillis());
    }

    @Transactional(readOnly = true)
    public Page<ArchivedSessionEntity> listArchived(String userId, int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(0, page), normalizePageSize(size));
        if (userId == null || userId.isBlank()) {
            return archivedSessionRepository.findAllByOrderByArchivedAtDesc(pageable);
        }
        return archivedSessionRepository.findByUserIdOrderByArchivedAtDesc(userId.trim(), pageable);
    }

    @Transactional(readOnly = true)
    public ArchivedSessionEntity findArchived(String sessionId) {
        return archivedSessionRepository.findById(sessionId)
                .orElseThrow(() -> ApiException.notFound("归档会话不存在"));
    }

    public List<Message> messages(ArchivedSessionEntity entity) {
        return readMessages(entity.getMessagesJson());
    }

    public Session restore(String sessionId) {
        LeaseLockManager.Lease lease = lockManager.acquire(
                sessionLockKey(sessionId), leaseDuration, waitTimeout);
        try (lease) {
            Session restored = transactionTemplate.execute(status -> restoreInTransaction(sessionId));
            if (restored == null) {
                throw ApiException.notFound("归档会话不存在");
            }
            return restored;
        }
    }

    public CleanupResult cleanup(LocalDateTime archivedBefore,
                                 LocalDateTime expiredBefore,
                                 Integer requestedLimit,
                                 boolean dryRun) {
        if (archivedBefore == null && expiredBefore == null) {
            throw ApiException.badRequest("必须指定 archivedBefore 或 expiredBefore");
        }
        int limit = normalizeCleanupLimit(requestedLimit);
        List<ArchivedSessionEntity> candidates = archivedSessionRepository.findCleanupCandidates(
                archivedBefore, expiredBefore, PageRequest.of(0, limit));
        if (dryRun) {
            return new CleanupResult(candidates.size(), 0, 0, 0,
                    true, limit, archivedBefore, expiredBefore);
        }

        int deleted = 0;
        int skippedLocked = 0;
        int skippedChanged = 0;
        for (ArchivedSessionEntity candidate : candidates) {
            Optional<LeaseLockManager.Lease> lock = lockManager.tryAcquire(
                    sessionLockKey(candidate.getId()), leaseDuration);
            if (lock.isEmpty()) {
                skippedLocked++;
                continue;
            }
            try (LeaseLockManager.Lease lease = lock.get()) {
                Boolean removed = transactionTemplate.execute(status -> deleteIfStillMatching(
                        candidate.getId(), archivedBefore, expiredBefore));
                if (Boolean.TRUE.equals(removed)) {
                    deleted++;
                } else {
                    skippedChanged++;
                }
            }
        }
        return new CleanupResult(candidates.size(), deleted, skippedLocked, skippedChanged,
                false, limit, archivedBefore, expiredBefore);
    }

    @Transactional(readOnly = true)
    public ArchiveStats stats() {
        LocalDateTime now = LocalDateTime.now();
        long activeSessions = sessionRepository.count();
        long activeExpired = sessionRepository.countByExpiresAtBefore(now);
        long archivedSessions = archivedSessionRepository.count();
        long archivedExpired = archivedSessionRepository.countByExpiresAtBefore(now);
        long archivedMessages = Optional.ofNullable(archivedSessionRepository.sumMessageCount()).orElse(0L);
        return new ArchiveStats(
                activeSessions,
                activeExpired,
                archivedSessions,
                archivedExpired,
                archivedMessages,
                archivedSessionRepository.findOldestArchivedAt(),
                archivedSessionRepository.findNewestArchivedAt(),
                archivedSessionRepository.findOldestExpiresAt(),
                archivedSessionRepository.findNewestExpiresAt(),
                properties.getSession().getArchiveAfterDays(),
                properties.getSession().getRetentionDays());
    }

    private Session restoreInTransaction(String sessionId) {
        ArchivedSessionEntity archived = archivedSessionRepository.findById(sessionId)
                .orElseThrow(() -> ApiException.notFound("归档会话不存在"));
        if (sessionRepository.existsById(sessionId)) {
            throw ApiException.conflict("活跃会话已存在，无法重复恢复");
        }
        LocalDateTime now = LocalDateTime.now();
        SessionEntity active = new SessionEntity();
        active.setId(archived.getId());
        active.setUserId(archived.getUserId());
        active.setApiKeyId(archived.getApiKeyId());
        active.setTitle(archived.getTitle());
        active.setCurrentModel(archived.getCurrentModel());
        active.setMessagesJson(archived.getMessagesJson());
        active.setMessageCount(archived.getMessageCount());
        active.setStatus(ACTIVE_STATUS);
        active.setCreatedAt(archived.getCreatedAt());
        active.setUpdatedAt(now);
        active.setExpiresAt(now.plusDays(Math.max(1, properties.getSession().getRetentionDays())));
        SessionEntity saved = sessionRepository.save(active);
        archivedSessionRepository.delete(archived);
        return toSession(saved);
    }

    private boolean deleteIfStillMatching(String sessionId,
                                          LocalDateTime archivedBefore,
                                          LocalDateTime expiredBefore) {
        ArchivedSessionEntity current = archivedSessionRepository.findById(sessionId).orElse(null);
        if (current == null || !matches(current, archivedBefore, expiredBefore)) {
            return false;
        }
        archivedSessionRepository.delete(current);
        return true;
    }

    private boolean matches(ArchivedSessionEntity entity,
                            LocalDateTime archivedBefore,
                            LocalDateTime expiredBefore) {
        boolean archiveMatches = archivedBefore != null
                && entity.getArchivedAt() != null
                && !entity.getArchivedAt().isAfter(archivedBefore);
        boolean expiredMatches = expiredBefore != null
                && entity.getExpiresAt() != null
                && !entity.getExpiresAt().isAfter(expiredBefore);
        return archiveMatches || expiredMatches;
    }

    private Session toSession(SessionEntity entity) {
        return Session.builder()
                .id(entity.getId())
                .userId(entity.getUserId())
                .apiKeyId(entity.getApiKeyId())
                .title(entity.getTitle())
                .currentModel(entity.getCurrentModel())
                .status(entity.getStatus() == null ? ACTIVE_STATUS : entity.getStatus())
                .messages(readMessages(entity.getMessagesJson()))
                .messageCount(entity.getMessageCount())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .expiresAt(entity.getExpiresAt())
                .build();
    }

    private List<Message> readMessages(String messagesJson) {
        if (messagesJson == null || messagesJson.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return objectMapper.readValue(messagesJson, new TypeReference<List<Message>>() { });
        } catch (Exception exception) {
            return new ArrayList<>();
        }
    }

    private String sessionLockKey(String sessionId) {
        return "session:" + sessionId;
    }

    private int normalizePageSize(int size) {
        return Math.min(MAX_PAGE_SIZE, Math.max(1, size));
    }

    private int normalizeCleanupLimit(Integer requestedLimit) {
        int fallback = Math.max(1, properties.getSession().getArchiveBatchSize());
        int limit = requestedLimit == null || requestedLimit <= 0 ? fallback : requestedLimit;
        return Math.min(MAX_CLEANUP_LIMIT, limit);
    }

    public record CleanupResult(
            int matched,
            int deleted,
            int skippedLocked,
            int skippedChanged,
            boolean dryRun,
            int limit,
            LocalDateTime archivedBefore,
            LocalDateTime expiredBefore
    ) {
    }

    public record ArchiveStats(
            long activeSessions,
            long activeExpiredSessions,
            long archivedSessions,
            long archivedExpiredSessions,
            long archivedTotalMessages,
            LocalDateTime archivedOldestAt,
            LocalDateTime archivedNewestAt,
            LocalDateTime archivedEarliestExpiresAt,
            LocalDateTime archivedLatestExpiresAt,
            int archiveAfterDays,
            int retentionDays
    ) {
    }
}
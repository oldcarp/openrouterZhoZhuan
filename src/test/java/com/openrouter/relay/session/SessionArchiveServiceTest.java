package com.openrouter.relay.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.coordination.InMemoryLeaseLockManager;
import com.openrouter.relay.coordination.LeaseLockManager;
import com.openrouter.relay.model.ArchivedSessionEntity;
import com.openrouter.relay.model.ArchivedSessionRepository;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionArchiveServiceTest {

    private final SessionRepository sessionRepository = mock(SessionRepository.class);
    private final ArchivedSessionRepository archivedRepository = mock(ArchivedSessionRepository.class);
    private final InMemoryLeaseLockManager lockManager = new InMemoryLeaseLockManager();
    private final RelayProperties properties = new RelayProperties();
    private final PlatformTransactionManager transactionManager = new NoOpTransactionManager();
    private SessionArchiveService service;

    @BeforeEach
    void setUp() {
        properties.getSession().setRetentionDays(30);
        properties.getSession().setArchiveBatchSize(200);
        properties.getSession().setArchiveAfterDays(7);
        service = new SessionArchiveService(sessionRepository, archivedRepository,
                new ObjectMapper(), lockManager, transactionManager, properties);
    }

    @Test
    void listsArchivedSessionsWithClampedPageSizeAndUserFilter() {
        ArchivedSessionEntity entity = archived("s-list");
        Page<ArchivedSessionEntity> page = new PageImpl<>(List.of(entity),
                PageRequest.of(0, 100), 1);
        when(archivedRepository.findByUserIdOrderByArchivedAtDesc(eq("u-1"), any(Pageable.class)))
                .thenReturn(page);

        Page<ArchivedSessionEntity> result = service.listArchived("u-1", 0, 500);

        assertThat(result.getContent()).extracting(ArchivedSessionEntity::getId).containsExactly("s-list");
        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(archivedRepository).findByUserIdOrderByArchivedAtDesc(eq("u-1"), captor.capture());
        assertThat(captor.getValue().getPageSize()).isEqualTo(100);
    }

    @Test
    void restoreMovesSessionToActiveTableAndRefreshesExpiry() {
        ArchivedSessionEntity archived = archived("s-restore");
        when(archivedRepository.findById("s-restore")).thenReturn(Optional.of(archived));
        when(sessionRepository.existsById("s-restore")).thenReturn(false);
        when(sessionRepository.save(any(SessionEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Session restored = service.restore("s-restore");

        assertThat(restored.getStatus()).isEqualTo("active");
        assertThat(restored.getMessages()).extracting(Message::getContent).containsExactly("old-1", "old-2");
        assertThat(restored.getUpdatedAt()).isAfter(LocalDateTime.now().minusMinutes(1));
        assertThat(restored.getExpiresAt()).isAfter(LocalDateTime.now().plusDays(29));
        verify(archivedRepository).delete(archived);
    }

    @Test
    void cleanupDryRunCountsCandidatesWithoutDeleting() {
        LocalDateTime cutoff = LocalDateTime.now();
        when(archivedRepository.findCleanupCandidates(eq(cutoff), eq(null), any(Pageable.class)))
                .thenReturn(List.of(archived("s-dry-1"), archived("s-dry-2")));

        SessionArchiveService.CleanupResult result = service.cleanup(cutoff, null, 10, true);

        assertThat(result.matched()).isEqualTo(2);
        assertThat(result.deleted()).isZero();
        assertThat(result.dryRun()).isTrue();
        verify(archivedRepository, never()).delete(any());
    }

    @Test
    void cleanupSkipsLockedSessionAndDeletesUnlockedCandidate() throws Exception {
        LocalDateTime cutoff = LocalDateTime.now();
        ArchivedSessionEntity locked = archived("s-locked");
        ArchivedSessionEntity unlocked = archived("s-unlocked");
        when(archivedRepository.findCleanupCandidates(eq(cutoff), eq(null), any(Pageable.class)))
                .thenReturn(List.of(locked, unlocked));
        when(archivedRepository.findById("s-unlocked")).thenReturn(Optional.of(unlocked));
        LeaseLockManager.Lease held = lockManager.tryAcquire("session:s-locked",
                java.time.Duration.ofSeconds(10)).orElseThrow();
        try {
            SessionArchiveService.CleanupResult result = service.cleanup(cutoff, null, 10, false);

            assertThat(result.deleted()).isEqualTo(1);
            assertThat(result.skippedLocked()).isEqualTo(1);
            assertThat(result.skippedChanged()).isZero();
            verify(archivedRepository).delete(unlocked);
            verify(archivedRepository, never()).delete(locked);
        } finally {
            held.close();
        }
    }

    @Test
    void statsAggregatesCountsMessagesAndTimestamps() {
        LocalDateTime oldest = LocalDateTime.now().minusDays(5);
        LocalDateTime newest = LocalDateTime.now().minusDays(1);
        when(sessionRepository.count()).thenReturn(10L);
        when(sessionRepository.countByExpiresAtBefore(any())).thenReturn(2L);
        when(archivedRepository.count()).thenReturn(4L);
        when(archivedRepository.countByExpiresAtBefore(any())).thenReturn(1L);
        when(archivedRepository.sumMessageCount()).thenReturn(17L);
        when(archivedRepository.findOldestArchivedAt()).thenReturn(oldest);
        when(archivedRepository.findNewestArchivedAt()).thenReturn(newest);
        when(archivedRepository.findOldestExpiresAt()).thenReturn(newest.plusDays(20));
        when(archivedRepository.findNewestExpiresAt()).thenReturn(newest.plusDays(30));

        SessionArchiveService.ArchiveStats stats = service.stats();

        assertThat(stats.activeSessions()).isEqualTo(10);
        assertThat(stats.activeExpiredSessions()).isEqualTo(2);
        assertThat(stats.archivedSessions()).isEqualTo(4);
        assertThat(stats.archivedExpiredSessions()).isEqualTo(1);
        assertThat(stats.archivedTotalMessages()).isEqualTo(17);
        assertThat(stats.archivedOldestAt()).isEqualTo(oldest);
        assertThat(stats.archiveAfterDays()).isEqualTo(7);
        assertThat(stats.retentionDays()).isEqualTo(30);
    }

    @Test
    void cleanupRequiresAtLeastOneCutoff() {
        assertThatThrownBy(() -> service.cleanup(null, null, 10, false))
                .isInstanceOf(com.openrouter.relay.exception.ApiException.class)
                .hasMessageContaining("archivedBefore");
    }

    private ArchivedSessionEntity archived(String id) {
        ArchivedSessionEntity entity = new ArchivedSessionEntity();
        entity.setId(id);
        entity.setUserId("u-1");
        entity.setApiKeyId("key-1");
        entity.setTitle("title");
        entity.setCurrentModel("model-old");
        entity.setMessagesJson("[{\"role\":\"user\",\"content\":\"old-1\"},"
                + "{\"role\":\"assistant\",\"content\":\"old-2\"}]");
        entity.setMessageCount(2);
        entity.setCreatedAt(LocalDateTime.now().minusDays(20));
        entity.setUpdatedAt(LocalDateTime.now().minusDays(10));
        entity.setExpiresAt(LocalDateTime.now().plusDays(10));
        entity.setArchivedAt(LocalDateTime.now().minusDays(3));
        return entity;
    }

    private static final class NoOpTransactionManager implements PlatformTransactionManager {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    }
}
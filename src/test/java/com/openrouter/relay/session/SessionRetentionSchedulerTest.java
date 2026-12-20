package com.openrouter.relay.session;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.model.ArchivedSessionEntity;
import com.openrouter.relay.model.ArchivedSessionRepository;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionRetentionSchedulerTest {

    @Test
    void cleansExpiredRowsAndArchivesInactiveActiveSessions() {
        SessionRepository sessionRepository = mock(SessionRepository.class);
        ArchivedSessionRepository archivedRepository = mock(ArchivedSessionRepository.class);
        RelayProperties properties = new RelayProperties();
        properties.getSession().setArchiveAfterDays(7);
        properties.getSession().setArchiveBatchSize(2);
        SessionEntity first = session("s-1");
        SessionEntity second = session("s-2");
        List<SessionEntity> candidates = List.of(first, second);
        when(sessionRepository.findArchiveCandidates(eq("active"), any(LocalDateTime.class),
                any(LocalDateTime.class), any(Pageable.class))).thenReturn(candidates, List.of());
        when(sessionRepository.deleteByExpiresAtBefore(any(LocalDateTime.class))).thenReturn(2);
        when(archivedRepository.deleteByExpiresAtBefore(any(LocalDateTime.class))).thenReturn(3);
        when(sessionRepository.deleteIfUnchanged(eq("s-1"), eq("active"), eq(first.getUpdatedAt())))
                .thenReturn(1);
        when(sessionRepository.deleteIfUnchanged(eq("s-2"), eq("active"), eq(second.getUpdatedAt())))
                .thenReturn(0);
        SessionRetentionScheduler scheduler = new SessionRetentionScheduler(
                sessionRepository, archivedRepository, properties);

        scheduler.maintainSessions();

        verify(archivedRepository).deleteByExpiresAtBefore(any(LocalDateTime.class));
        verify(sessionRepository).deleteByExpiresAtBefore(any(LocalDateTime.class));
        verify(sessionRepository, times(2)).findArchiveCandidates(eq("active"), any(LocalDateTime.class),
                any(LocalDateTime.class), any(Pageable.class));
        ArgumentCaptor<List<ArchivedSessionEntity>> saved = ArgumentCaptor.forClass(List.class);
        verify(archivedRepository).saveAll(saved.capture());
        assertThat(saved.getValue()).extracting(ArchivedSessionEntity::getId).containsExactly("s-1");
        assertThat(saved.getValue()).allSatisfy(item -> {
            assertThat(item.getArchivedAt()).isNotNull();
            assertThat(item.getMessagesJson()).isEqualTo("[]");
        });
        verify(sessionRepository).deleteIfUnchanged("s-1", "active", first.getUpdatedAt());
        verify(sessionRepository).deleteIfUnchanged("s-2", "active", second.getUpdatedAt());
    }

    @Test
    void skipsArchivingWhenArchiveAfterDaysIsDisabled() {
        SessionRepository sessionRepository = mock(SessionRepository.class);
        ArchivedSessionRepository archivedRepository = mock(ArchivedSessionRepository.class);
        RelayProperties properties = new RelayProperties();
        properties.getSession().setArchiveAfterDays(0);
        SessionRetentionScheduler scheduler = new SessionRetentionScheduler(
                sessionRepository, archivedRepository, properties);

        scheduler.maintainSessions();

        verify(sessionRepository, never()).findArchiveCandidates(anyString(), any(), any(), any());
        verify(archivedRepository, never()).saveAll(anyList());
    }

    private SessionEntity session(String id) {
        SessionEntity entity = new SessionEntity();
        entity.setId(id);
        entity.setUserId("u-1");
        entity.setCurrentModel("model-a");
        entity.setMessagesJson("[]");
        entity.setMessageCount(0);
        entity.setStatus("active");
        entity.setCreatedAt(LocalDateTime.now().minusDays(20));
        entity.setUpdatedAt(LocalDateTime.now().minusDays(10));
        entity.setExpiresAt(LocalDateTime.now().plusDays(10));
        return entity;
    }
}

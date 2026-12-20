package com.openrouter.relay.session.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.model.ArchivedSessionEntity;
import com.openrouter.relay.model.ArchivedSessionRepository;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SqliteSessionStoreTest {

    @Test
    void createsAppendsAndReadsSessionFromSqlite() {
        SessionRepository repository = mock(SessionRepository.class);
        ArchivedSessionRepository archivedRepository = mock(ArchivedSessionRepository.class);
        SessionEntity entity = new SessionEntity();
        entity.setId("s-1");
        entity.setUserId("u-1");
        entity.setCurrentModel("model-a");
        entity.setMessagesJson("[]");
        when(repository.findById("s-1")).thenReturn(Optional.of(entity));
        when(repository.save(any(SessionEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        SqliteSessionStore store = new SqliteSessionStore(repository, archivedRepository, new ObjectMapper(), 30);

        Session created = store.create("u-1", "key-1");
        assertThat(created.getId()).isNotBlank();
        assertThat(created.getUserId()).isEqualTo("u-1");
        assertThat(created.getStatus()).isEqualTo("active");
        assertThat(created.getExpiresAt()).isAfter(LocalDateTime.now());

        store.append("s-1", Message.builder().role("user").content("hello").build(), "model-a");
        Session session = store.find("s-1").orElseThrow();
        assertThat(session.getMessages()).hasSize(1);
        assertThat(session.getMessages().get(0).getContent()).isEqualTo("hello");
    }

    @Test
    void findsArchivedSessionAndRestoresItOnAppend() {
        SessionRepository repository = mock(SessionRepository.class);
        ArchivedSessionRepository archivedRepository = mock(ArchivedSessionRepository.class);
        ArchivedSessionEntity archived = archivedSession("s-arch");
        when(repository.findById("s-arch")).thenReturn(Optional.empty());
        when(archivedRepository.findById("s-arch")).thenReturn(Optional.of(archived));
        when(repository.save(any(SessionEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        SqliteSessionStore store = new SqliteSessionStore(repository, archivedRepository, new ObjectMapper(), 30);

        Session found = store.find("s-arch").orElseThrow();
        assertThat(found.getStatus()).isEqualTo("archived");
        assertThat(found.getMessages()).extracting(Message::getContent).containsExactly("old");

        Session restored = store.append("s-arch",
                Message.builder().role("user").content("continue").build(), "model-new");

        assertThat(restored.getStatus()).isEqualTo("active");
        assertThat(restored.getCurrentModel()).isEqualTo("model-new");
        assertThat(restored.getMessages()).extracting(Message::getContent).containsExactly("old", "continue");
        assertThat(restored.getExpiresAt()).isAfter(LocalDateTime.now());
        ArgumentCaptor<SessionEntity> saved = ArgumentCaptor.forClass(SessionEntity.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo("active");
        verify(archivedRepository).delete(archived);
    }

    private ArchivedSessionEntity archivedSession(String id) {
        ArchivedSessionEntity entity = new ArchivedSessionEntity();
        entity.setId(id);
        entity.setUserId("u-1");
        entity.setApiKeyId("key-1");
        entity.setCurrentModel("model-old");
        entity.setMessagesJson("[{\"role\":\"user\",\"content\":\"old\"}]");
        entity.setMessageCount(1);
        entity.setCreatedAt(LocalDateTime.now().minusDays(20));
        entity.setUpdatedAt(LocalDateTime.now().minusDays(10));
        entity.setExpiresAt(LocalDateTime.now().plusDays(10));
        entity.setArchivedAt(LocalDateTime.now().minusDays(3));
        return entity;
    }
}

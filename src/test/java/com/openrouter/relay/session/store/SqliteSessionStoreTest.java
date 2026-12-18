package com.openrouter.relay.session.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SqliteSessionStoreTest {

    @Test
    void createsAppendsAndReadsSessionFromSqlite() {
        SessionRepository repository = mock(SessionRepository.class);
        SessionEntity entity = new SessionEntity();
        entity.setId("s-1");
        entity.setUserId("u-1");
        entity.setCurrentModel("model-a");
        entity.setMessagesJson("[]");
        when(repository.findById("s-1")).thenReturn(java.util.Optional.of(entity));
        when(repository.save(any(SessionEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        SqliteSessionStore store = new SqliteSessionStore(repository, new ObjectMapper(), 30);

        Session created = store.create("u-1", "key-1");
        assertThat(created.getId()).isNotBlank();
        assertThat(created.getUserId()).isEqualTo("u-1");

        store.append("s-1", Message.builder().role("user").content("hello").build(), "model-a");
        Session session = store.find("s-1").orElseThrow();
        assertThat(session.getMessages()).hasSize(1);
        assertThat(session.getMessages().get(0).getContent()).isEqualTo("hello");
    }
}
package com.openrouter.relay.session;

import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.session.store.InMemorySessionStore;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InMemorySessionStoreTest {

    private final SessionStore store = new InMemorySessionStore();

    @Test
    void createsAndAppendsSessionMessages() {
        Session session = store.create("user-1", "key-1");
        assertThat(session.getMessageCount()).isZero();

        Session updated = store.append(session.getId(),
                Message.builder().role("user").content("hello").build(), "model-1");

        assertThat(updated.getMessageCount()).isEqualTo(1);
        assertThat(updated.getCurrentModel()).isEqualTo("model-1");
        assertThat(updated.getMessages()).hasSize(1);
        assertThat(store.find(session.getId())).isPresent();
    }
}

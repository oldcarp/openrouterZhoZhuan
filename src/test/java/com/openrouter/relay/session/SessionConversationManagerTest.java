package com.openrouter.relay.session;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.session.store.InMemorySessionStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SessionConversationManagerTest {

    @Test
    void appendsOnlyNewMessageToStoredHistoryAndPersistsActualModel() {
        SessionStore store = new InMemorySessionStore();
        Session session = store.create("u-1", "key-1");
        store.append(session.getId(), message("user", "remember PINE-7391"), "model-a");
        store.append(session.getId(), message("assistant", "stored"), "model-a");
        SessionConversationManager manager = new SessionConversationManager(store);
        ChatRequest request = ChatRequest.builder()
                .sessionId(session.getId())
                .messages(List.of(message("user", "what is my code")))
                .build();

        SessionConversationManager.SessionTurn turn = manager.begin(request, "u-1", "key-1");

        assertThat(request.getSessionId()).isEqualTo(session.getId());
        assertThat(request.getMessages()).extracting(Message::getContent)
                .containsExactly("remember PINE-7391", "stored", "what is my code");
        turn.complete("model-b", message("assistant", "PINE-7391"));
        Session updated = store.find(session.getId()).orElseThrow();
        assertThat(updated.getMessages()).extracting(Message::getContent)
                .containsExactly("remember PINE-7391", "stored", "what is my code", "PINE-7391");
        assertThat(updated.getCurrentModel()).isEqualTo("model-b");
        assertThat(updated.getMessageCount()).isEqualTo(4);
    }

    @Test
    void acceptsClientFullHistoryWithoutDuplicatingStoredMessages() {
        SessionStore store = new InMemorySessionStore();
        Session session = store.create("u-1", "key-1");
        Message first = message("user", "first");
        Message answer = message("assistant", "answer");
        store.append(session.getId(), first, "model-a");
        store.append(session.getId(), answer, "model-a");
        SessionConversationManager manager = new SessionConversationManager(store);
        ChatRequest request = ChatRequest.builder()
                .sessionId(session.getId())
                .messages(List.of(first, answer, message("user", "second")))
                .build();

        SessionConversationManager.SessionTurn turn = manager.begin(request, "u-1", "key-1");
        turn.complete("model-b", message("assistant", "second-answer"));

        Session updated = store.find(session.getId()).orElseThrow();
        assertThat(updated.getMessages()).extracting(Message::getContent)
                .containsExactly("first", "answer", "second", "second-answer");
        assertThat(updated.getCurrentModel()).isEqualTo("model-b");
    }

    @Test
    void preservesStoredAssistantModelWhenClientResendsHistoryWithoutProvenance() {
        SessionStore store = new InMemorySessionStore();
        Session session = store.create("u-1", "key-1");
        Message first = message("user", "first");
        store.append(session.getId(), first, "model-a");
        store.append(session.getId(), Message.builder().role("assistant").content("answer")
                .model("relay-a").upstreamModel("provider-a").build(), "relay-a");
        SessionConversationManager manager = new SessionConversationManager(store);
        ChatRequest request = ChatRequest.builder()
                .sessionId(session.getId())
                .messages(List.of(first, message("assistant", "answer"), message("user", "second")))
                .build();

        SessionConversationManager.SessionTurn turn = manager.begin(request, "u-1", "key-1");

        assertThat(request.getMessages()).hasSize(3);
        assertThat(request.getMessages().get(1).getModel()).isEqualTo("relay-a");
        assertThat(request.getMessages().get(1).getUpstreamModel()).isEqualTo("provider-a");
        turn.complete("relay-b", Message.builder().role("assistant").content("second-answer")
                .model("relay-b").upstreamModel("provider-b").build());
        Session updated = store.find(session.getId()).orElseThrow();
        assertThat(updated.getMessages()).hasSize(4);
        assertThat(updated.getMessages().get(1).getModel()).isEqualTo("relay-a");
        assertThat(updated.getMessages().get(1).getUpstreamModel()).isEqualTo("provider-a");
    }
    @Test
    void serializesConcurrentTurnsForSameSessionWithoutLosingMessages() throws Exception {
        SessionStore store = new InMemorySessionStore();
        Session session = store.create("u-1", "key-1");
        store.append(session.getId(), message("user", "seed"), "model-a");
        store.append(session.getId(), message("assistant", "seed-answer"), "model-a");
        SessionConversationManager manager = new SessionConversationManager(store);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        Future<?> first = pool.submit(() -> runTurn(manager, session.getId(), "a", start));
        Future<?> second = pool.submit(() -> runTurn(manager, session.getId(), "b", start));

        start.countDown();
        first.get(5, TimeUnit.SECONDS);
        second.get(5, TimeUnit.SECONDS);
        pool.shutdownNow();

        Session updated = store.find(session.getId()).orElseThrow();
        assertThat(updated.getMessages()).extracting(Message::getContent)
                .contains("seed", "seed-answer", "a", "answer-a", "b", "answer-b");
        assertThat(updated.getMessages()).hasSize(6);
    }

    @Test
    void createsCustomSessionIdWithoutLeavingAnOrphanSession() {
        SessionStore store = new InMemorySessionStore();
        SessionConversationManager manager = new SessionConversationManager(store);
        ChatRequest request = ChatRequest.builder().sessionId("s-custom")
                .messages(List.of(message("user", "hello"))).build();

        SessionConversationManager.SessionTurn turn = manager.begin(request, "u-1", "key-1");
        turn.complete("model-a", message("assistant", "world"));

        assertThat(store.list("u-1")).extracting(Session::getId).containsExactly("s-custom");
        assertThat(store.find("s-custom").orElseThrow().getMessages()).hasSize(2);
    }

    @Test
    void rejectsSessionOwnedByAnotherUser() {
        SessionStore store = new InMemorySessionStore();
        Session session = store.create("owner", "key-owner");
        SessionConversationManager manager = new SessionConversationManager(store);
        ChatRequest request = ChatRequest.builder()
                .sessionId(session.getId())
                .messages(List.of(message("user", "hello")))
                .build();

        assertThatThrownBy(() -> manager.begin(request, "other-user", "key-other"))
                .isInstanceOf(ApiException.class)
                .satisfies(exception -> assertThat(((ApiException) exception).getStatus().value()).isEqualTo(404));
    }

    private void runTurn(SessionConversationManager manager, String sessionId,
                         String text, CountDownLatch start) {
        try {
            start.await();
            SessionConversationManager.SessionTurn turn = manager.begin(ChatRequest.builder()
                    .sessionId(sessionId)
                    .messages(List.of(message("user", text)))
                    .build(), "u-1", "key-1");
            Thread.sleep(100L);
            turn.complete("model-" + text, message("assistant", "answer-" + text));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private Message message(String role, String content) {
        return Message.builder().role(role).content(content).build();
    }
}

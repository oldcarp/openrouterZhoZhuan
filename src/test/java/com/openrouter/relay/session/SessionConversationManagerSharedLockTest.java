package com.openrouter.relay.session;

import com.openrouter.relay.coordination.JdbcLeaseLockManager;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.session.store.InMemorySessionStore;
import com.openrouter.relay.testsupport.SqliteTestDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class SessionConversationManagerSharedLockTest {

    @TempDir
    Path tempDir;

    @Test
    void serializesSameSessionAcrossTwoApplicationInstances() throws Exception {
        JdbcLeaseLockManager firstLocks = new JdbcLeaseLockManager(
                SqliteTestDatabase.jdbc(tempDir, "sessions.db"), "node-a");
        JdbcLeaseLockManager secondLocks = new JdbcLeaseLockManager(
                SqliteTestDatabase.jdbc(tempDir, "sessions.db"), "node-b");
        SessionStore store = new InMemorySessionStore();
        Session session = store.create("u-1", "key-1");
        store.append(session.getId(), message("user", "seed"), "model-a");
        store.append(session.getId(), message("assistant", "seed-answer"), "model-a");
        SessionConversationManager first = manager(store, firstLocks);
        SessionConversationManager second = manager(store, secondLocks);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> left = pool.submit(() -> runTurn(first, session.getId(), "a", start));
            Future<?> right = pool.submit(() -> runTurn(second, session.getId(), "b", start));
            start.countDown();
            left.get(8, TimeUnit.SECONDS);
            right.get(8, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            firstLocks.close();
            secondLocks.close();
        }

        Session updated = store.find(session.getId()).orElseThrow();
        assertThat(updated.getMessages()).extracting(Message::getContent)
                .contains("seed", "seed-answer", "a", "answer-a", "b", "answer-b");
        assertThat(updated.getMessages()).hasSize(6);
    }

    private SessionConversationManager manager(SessionStore store, JdbcLeaseLockManager locks) {
        return new SessionConversationManager(store, locks, Duration.ofSeconds(2), Duration.ofSeconds(5));
    }

    private void runTurn(SessionConversationManager manager, String sessionId,
                         String text, CountDownLatch start) {
        try {
            start.await();
            SessionConversationManager.SessionTurn turn = manager.begin(ChatRequest.builder()
                    .sessionId(sessionId)
                    .messages(List.of(message("user", text)))
                    .build(), "u-1", "key-1");
            Thread.sleep(150L);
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
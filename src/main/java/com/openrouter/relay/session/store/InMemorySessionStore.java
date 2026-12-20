package com.openrouter.relay.session.store;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.session.SessionStore;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public class InMemorySessionStore implements SessionStore {

    private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();

    @Override
    public Session create(String userId, String apiKeyId) {
        Session session = Session.builder()
                .id("s-" + UUID.randomUUID())
                .userId(userId)
                .apiKeyId(apiKeyId)
                .currentModel("")
                .status("active")
                .messages(new ArrayList<>())
                .messageCount(0)
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();
        sessions.put(session.getId(), session);
        return session;
    }

    @Override
    public Session append(String sessionId, Message message, String modelId) {
        Session session = find(sessionId).orElseThrow(() -> ApiException.notFound("会话不存在"));
        synchronized (session) {
            List<Message> messages = new ArrayList<>(session.getMessages());
            messages.add(message);
            session.setMessages(messages);
            session.setMessageCount(messages.size());
            session.setCurrentModel(modelId);
            session.setStatus("active");
            session.setUpdatedAt(LocalDateTime.now());
        }
        sessions.put(sessionId, session);
        return session;
    }

    @Override
    public Optional<Session> find(String sessionId) {
        return Optional.ofNullable(sessionId == null ? null : sessions.get(sessionId));
    }

    @Override
    public Session save(Session session) {
        sessions.put(session.getId(), session);
        return session;
    }

    @Override
    public List<Session> list(String userId) {
        return sessions.values().stream()
                .filter(session -> session.getUserId().equals(userId))
                .sorted(Comparator.comparing(Session::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }
}

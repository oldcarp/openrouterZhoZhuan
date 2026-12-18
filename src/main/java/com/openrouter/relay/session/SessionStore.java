package com.openrouter.relay.session;

import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;

import java.util.List;
import java.util.Optional;

public interface SessionStore {
    Session create(String userId, String apiKeyId);
    Session append(String sessionId, Message message, String modelId);
    Session save(Session session);
    Optional<Session> find(String sessionId);
    List<Session> list(String userId);
}

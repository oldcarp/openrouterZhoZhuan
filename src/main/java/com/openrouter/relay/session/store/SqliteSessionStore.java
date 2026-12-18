package com.openrouter.relay.session.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import com.openrouter.relay.session.SessionStore;
import lombok.RequiredArgsConstructor;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@RequiredArgsConstructor
public class SqliteSessionStore implements SessionStore {

    private final SessionRepository sessionRepository;
    private final ObjectMapper objectMapper;
    private final int retentionDays;

    @Override
    public Session create(String userId, String apiKeyId) {
        SessionEntity entity = new SessionEntity();
        entity.setId("s-" + UUID.randomUUID());
        entity.setUserId(userId);
        entity.setApiKeyId(apiKeyId);
        entity.setCurrentModel("");
        entity.setMessagesJson("[]");
        entity.setStatus("active");
        entity.setMessageCount(0);
        entity.setCreatedAt(LocalDateTime.now());
        entity.setUpdatedAt(LocalDateTime.now());
        entity.setExpiresAt(entity.getUpdatedAt().plusDays(retentionDays));
        sessionRepository.save(entity);
        return toSession(entity);
    }

    @Override
    public Session append(String sessionId, Message message, String modelId) {
        SessionEntity entity = sessionRepository.findById(sessionId)
                .orElseThrow(() -> ApiException.notFound("会话不存在"));
        List<Message> messages = readMessages(entity);
        messages.add(message);
        entity.setMessagesJson(writeMessages(messages));
        entity.setMessageCount(messages.size());
        entity.setCurrentModel(modelId);
        entity.setUpdatedAt(LocalDateTime.now());
        entity.setExpiresAt(entity.getUpdatedAt().plusDays(retentionDays));
        sessionRepository.save(entity);
        return toSession(entity);
    }

    @Override
    public Optional<Session> find(String sessionId) {
        return sessionId == null ? Optional.empty() : sessionRepository.findById(sessionId).map(this::toSession);
    }

    @Override
    public Session save(Session session) {
        SessionEntity entity = sessionRepository.findById(session.getId()).orElseGet(SessionEntity::new);
        entity.setId(session.getId());
        entity.setUserId(session.getUserId());
        entity.setApiKeyId(session.getApiKeyId());
        entity.setCurrentModel(session.getCurrentModel());
        entity.setMessagesJson(writeMessages(session.getMessages()));
        entity.setMessageCount(session.getMessageCount());
        entity.setStatus("active");
        entity.setCreatedAt(LocalDateTime.now());
        entity.setUpdatedAt(LocalDateTime.now());
        entity.setExpiresAt(LocalDateTime.now().plusDays(retentionDays));
        sessionRepository.save(entity);
        return toSession(entity);
    }

    public List<Session> list(String userId) {
        return sessionRepository.findByUserIdOrderByUpdatedAtDesc(userId).stream()
                .map(this::toSession)
                .toList();
    }

    private List<Message> readMessages(SessionEntity entity) {
        try {
            return objectMapper.readValue(entity.getMessagesJson(), new TypeReference<List<Message>>() { });
        } catch (Exception exception) {
            return new java.util.ArrayList<>();
        }
    }

    private String writeMessages(List<Message> messages) {
        try {
            return objectMapper.writeValueAsString(messages);
        } catch (Exception exception) {
            throw ApiException.upstream("会话消息序列化失败");
        }
    }

    private Session toSession(SessionEntity entity) {
        List<Message> messages = readMessages(entity);
        return Session.builder()
                .id(entity.getId())
                .userId(entity.getUserId())
                .apiKeyId(entity.getApiKeyId())
                .currentModel(entity.getCurrentModel())
                .messages(messages)
                .messageCount(messages.size())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }
}
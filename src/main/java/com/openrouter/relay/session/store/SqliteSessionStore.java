package com.openrouter.relay.session.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ArchivedSessionEntity;
import com.openrouter.relay.model.ArchivedSessionRepository;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import com.openrouter.relay.session.SessionStore;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@RequiredArgsConstructor
@Transactional
public class SqliteSessionStore implements SessionStore {

    private static final String ACTIVE_STATUS = "active";
    private static final String ARCHIVED_STATUS = "archived";

    private final SessionRepository sessionRepository;
    private final ArchivedSessionRepository archivedSessionRepository;
    private final ObjectMapper objectMapper;
    private final int retentionDays;

    @Override
    public Session create(String userId, String apiKeyId) {
        LocalDateTime now = LocalDateTime.now();
        SessionEntity entity = new SessionEntity();
        entity.setId("s-" + UUID.randomUUID());
        entity.setUserId(userId);
        entity.setApiKeyId(apiKeyId);
        entity.setCurrentModel("");
        entity.setMessagesJson("[]");
        entity.setStatus(ACTIVE_STATUS);
        entity.setMessageCount(0);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        entity.setExpiresAt(now.plusDays(retentionDays));
        sessionRepository.save(entity);
        return toSession(entity);
    }

    @Override
    public Session append(String sessionId, Message message, String modelId) {
        LocalDateTime now = LocalDateTime.now();
        SessionEntity entity = sessionRepository.findById(sessionId).orElse(null);
        ArchivedSessionEntity archived = null;
        if (entity == null) {
            archived = archivedSessionRepository.findById(sessionId)
                    .orElseThrow(() -> ApiException.notFound("会话不存在"));
            entity = restoreEntity(archived);
        }
        List<Message> messages = readMessages(entity);
        messages.add(message);
        entity.setMessagesJson(writeMessages(messages));
        entity.setMessageCount(messages.size());
        entity.setCurrentModel(modelId);
        entity.setStatus(ACTIVE_STATUS);
        entity.setUpdatedAt(now);
        entity.setExpiresAt(now.plusDays(retentionDays));
        SessionEntity saved = sessionRepository.save(entity);
        if (archived != null) {
            archivedSessionRepository.delete(archived);
        }
        return toSession(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Session> find(String sessionId) {
        if (sessionId == null) {
            return Optional.empty();
        }
        return sessionRepository.findById(sessionId)
                .map(this::toSession)
                .or(() -> archivedSessionRepository.findById(sessionId).map(this::toSession));
    }

    @Override
    public Session save(Session session) {
        LocalDateTime now = LocalDateTime.now();
        SessionEntity entity = sessionRepository.findById(session.getId()).orElse(null);
        ArchivedSessionEntity archived = null;
        if (entity == null) {
            archived = archivedSessionRepository.findById(session.getId()).orElse(null);
            entity = archived == null ? new SessionEntity() : restoreEntity(archived);
        }
        entity.setId(session.getId());
        entity.setUserId(session.getUserId());
        entity.setApiKeyId(session.getApiKeyId());
        entity.setTitle(session.getTitle());
        entity.setCurrentModel(session.getCurrentModel() == null ? "" : session.getCurrentModel());
        entity.setMessagesJson(writeMessages(session.getMessages()));
        entity.setMessageCount(session.getMessages() == null ? 0 : session.getMessages().size());
        entity.setStatus(ACTIVE_STATUS);
        entity.setCreatedAt(session.getCreatedAt() != null ? session.getCreatedAt()
                : archived != null ? archived.getCreatedAt() : now);
        entity.setUpdatedAt(now);
        entity.setExpiresAt(now.plusDays(retentionDays));
        SessionEntity saved = sessionRepository.save(entity);
        if (archived != null) {
            archivedSessionRepository.delete(archived);
        }
        return toSession(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Session> list(String userId) {
        return sessionRepository.findByUserIdOrderByUpdatedAtDesc(userId).stream()
                .map(this::toSession)
                .toList();
    }

    private SessionEntity restoreEntity(ArchivedSessionEntity archived) {
        SessionEntity entity = new SessionEntity();
        entity.setId(archived.getId());
        entity.setUserId(archived.getUserId());
        entity.setApiKeyId(archived.getApiKeyId());
        entity.setTitle(archived.getTitle());
        entity.setCurrentModel(archived.getCurrentModel());
        entity.setMessagesJson(archived.getMessagesJson());
        entity.setMessageCount(archived.getMessageCount());
        entity.setStatus(ACTIVE_STATUS);
        entity.setCreatedAt(archived.getCreatedAt());
        entity.setUpdatedAt(archived.getUpdatedAt());
        entity.setExpiresAt(archived.getExpiresAt());
        return entity;
    }

    private List<Message> readMessages(SessionEntity entity) {
        try {
            return objectMapper.readValue(entity.getMessagesJson(), new TypeReference<List<Message>>() { });
        } catch (Exception exception) {
            return new ArrayList<>();
        }
    }

    private String writeMessages(List<Message> messages) {
        try {
            return objectMapper.writeValueAsString(messages == null ? List.of() : messages);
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
                .title(entity.getTitle())
                .currentModel(entity.getCurrentModel())
                .status(entity.getStatus() == null ? ACTIVE_STATUS : entity.getStatus())
                .messages(messages)
                .messageCount(messages.size())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .expiresAt(entity.getExpiresAt())
                .build();
    }

    private Session toSession(ArchivedSessionEntity entity) {
        List<Message> messages = readArchivedMessages(entity);
        return Session.builder()
                .id(entity.getId())
                .userId(entity.getUserId())
                .apiKeyId(entity.getApiKeyId())
                .title(entity.getTitle())
                .currentModel(entity.getCurrentModel())
                .status(ARCHIVED_STATUS)
                .messages(messages)
                .messageCount(messages.size())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .expiresAt(entity.getExpiresAt())
                .build();
    }

    private List<Message> readArchivedMessages(ArchivedSessionEntity entity) {
        try {
            return objectMapper.readValue(entity.getMessagesJson(), new TypeReference<List<Message>>() { });
        } catch (Exception exception) {
            return new ArrayList<>();
        }
    }

}

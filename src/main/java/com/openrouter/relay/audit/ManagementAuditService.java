package com.openrouter.relay.audit;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class ManagementAuditService {

    private static final int MAX_PAGE_SIZE = 100;

    private final ManagementAuditRepository repository;
    private final ObjectMapper objectMapper;

    public ManagementAuditService(ManagementAuditRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public void record(HttpServletRequest request, String action, String targetType,
                       String targetId, Map<String, ?> details) {
        ManagementAuditEntity entity = new ManagementAuditEntity();
        Object user = request == null ? null : request.getAttribute("relay.user");
        if (user instanceof UserEntity userEntity) {
            entity.setActorUserId(userEntity.getId());
        }
        Object key = request == null ? null : request.getAttribute("relay.apiKey");
        if (key instanceof ApiKeyEntity apiKey) {
            entity.setActorApiKeyId(apiKey.getId());
        }
        entity.setAction(truncate(action, 64, "unknown"));
        entity.setTargetType(truncate(targetType, 32, "UNKNOWN"));
        entity.setTargetId(targetId == null ? null : truncate(targetId, 128, null));
        entity.setDetailJson(writeDetails(details));
        entity.setCreatedAt(LocalDateTime.now());
        repository.save(entity);
    }

    @Transactional(readOnly = true)
    public Page<ManagementAuditEntity> search(String actorUserId, String action,
                                              String targetType, int page, int size) {
        return repository.search(blankToNull(actorUserId), blankToNull(action), blankToNull(targetType),
                PageRequest.of(Math.max(0, page), Math.min(MAX_PAGE_SIZE, Math.max(1, size))));
    }

    public Map<String, Object> details(ManagementAuditEntity entity) {
        if (entity.getDetailJson() == null || entity.getDetailJson().isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(entity.getDetailJson(), new TypeReference<LinkedHashMap<String, Object>>() { });
        } catch (Exception exception) {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("raw", entity.getDetailJson());
            return fallback;
        }
    }

    private String writeDetails(Map<String, ?> details) {
        if (details == null || details.isEmpty()) {
            return "{}";
        }
        try {
            return objectMapper.writeValueAsString(details);
        } catch (Exception exception) {
            return "{\"error\":\"serialize_failed\"}";
        }
    }

    private String truncate(String value, int maxLength, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
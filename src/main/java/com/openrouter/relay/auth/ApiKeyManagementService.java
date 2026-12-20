package com.openrouter.relay.auth;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
public class ApiKeyManagementService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_RATE_LIMIT_RPM = 100_000;

    private final ApiKeyRepository apiKeyRepository;

    public ApiKeyManagementService(ApiKeyRepository apiKeyRepository) {
        this.apiKeyRepository = apiKeyRepository;
    }

    @Transactional(readOnly = true)
    public Page<ApiKeyEntity> listOwned(String userId, int page, int size) {
        return apiKeyRepository.findByUserIdOrderByCreatedAtDesc(userId, pageable(page, size));
    }

    @Transactional(readOnly = true)
    public Page<ApiKeyEntity> listAll(String userId, int page, int size) {
        Pageable pageable = pageable(page, size);
        if (userId == null || userId.isBlank()) {
            return apiKeyRepository.findAllByOrderByCreatedAtDesc(pageable);
        }
        return apiKeyRepository.findByUserIdOrderByCreatedAtDesc(userId.trim(), pageable);
    }

    @Transactional(readOnly = true)
    public ApiKeyEntity find(String keyId) {
        return apiKeyRepository.findById(keyId)
                .orElseThrow(() -> ApiException.notFound("API Key 不存在"));
    }

    @Transactional(readOnly = true)
    public ApiKeyEntity findOwned(String userId, String keyId) {
        ApiKeyEntity key = find(keyId);
        if (!key.getUserId().equals(userId)) {
            throw ApiException.notFound("API Key 不存在");
        }
        return key;
    }

    @Transactional
    public ApiKeyEntity revokeOwned(String userId, String keyId) {
        return changeEnabled(findOwned(userId, keyId), false);
    }

    @Transactional
    public ApiKeyEntity revoke(String keyId) {
        return changeEnabled(find(keyId), false);
    }

    @Transactional
    public ApiKeyEntity enable(String keyId) {
        return changeEnabled(find(keyId), true);
    }

    @Transactional
    public ApiKeyEntity updateExpiry(String keyId, LocalDateTime expiresAt) {
        ApiKeyEntity key = find(keyId);
        key.setExpiresAt(expiresAt);
        return apiKeyRepository.save(key);
    }

    @Transactional
    public ApiKeyEntity updateRateLimit(String keyId, Integer rateLimitRpm) {
        int normalized = rateLimitRpm == null ? 0 : rateLimitRpm;
        if (normalized < 0 || normalized > MAX_RATE_LIMIT_RPM) {
            throw ApiException.badRequest("API Key 请求频率限制必须在 0 到 100000 之间");
        }
        ApiKeyEntity key = find(keyId);
        key.setRateLimitRpm(normalized);
        return apiKeyRepository.save(key);
    }

    private ApiKeyEntity changeEnabled(ApiKeyEntity key, boolean enabled) {
        key.setEnabled(enabled);
        return apiKeyRepository.save(key);
    }

    private Pageable pageable(int page, int size) {
        return PageRequest.of(Math.max(0, page), Math.min(MAX_PAGE_SIZE, Math.max(1, size)));
    }
}
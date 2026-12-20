package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.ApiKeyExpiryRequest;
import com.openrouter.relay.api.dto.ApiKeyPageResponse;
import com.openrouter.relay.api.dto.ApiKeyRateLimitRequest;
import com.openrouter.relay.api.dto.ApiKeySummaryResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.auth.ApiKeyManagementService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/keys")
@RequiredArgsConstructor
public class AdminApiKeyController {

    private final ApiKeyManagementService apiKeyManagementService;
    private final ManagementAuditService auditService;

    @GetMapping
    public ApiKeyPageResponse list(@RequestParam(required = false) String userId,
                                   @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "20") int size,
                                   HttpServletRequest request) {
        requireAdmin(request);
        Page<ApiKeyEntity> result = apiKeyManagementService.listAll(userId, page, size);
        List<ApiKeySummaryResponse> items = result.getContent().stream()
                .map(ApiKeySummaryResponse::from)
                .toList();
        return ApiKeyPageResponse.builder()
                .page(result.getNumber())
                .size(result.getSize())
                .totalElements(result.getTotalElements())
                .totalPages(result.getTotalPages())
                .items(items)
                .build();
    }

    @GetMapping("/{keyId}")
    public ApiKeySummaryResponse get(@PathVariable String keyId, HttpServletRequest request) {
        requireAdmin(request);
        return ApiKeySummaryResponse.from(apiKeyManagementService.find(keyId));
    }

    @PostMapping("/{keyId}/revoke")
    public ApiKeySummaryResponse revoke(@PathVariable String keyId, HttpServletRequest request) {
        requireAdmin(request);
        ApiKeyEntity key = apiKeyManagementService.revoke(keyId);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("userId", key.getUserId());
        details.put("enabled", false);
        auditService.record(request, "api_key.revoke", "API_KEY", key.getId(), details);
        return ApiKeySummaryResponse.from(key);
    }

    @PostMapping("/{keyId}/enable")
    public ApiKeySummaryResponse enable(@PathVariable String keyId, HttpServletRequest request) {
        requireAdmin(request);
        ApiKeyEntity key = apiKeyManagementService.enable(keyId);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("userId", key.getUserId());
        details.put("enabled", true);
        auditService.record(request, "api_key.enable", "API_KEY", key.getId(), details);
        return ApiKeySummaryResponse.from(key);
    }

    @PutMapping("/{keyId}/expiry")
    public ApiKeySummaryResponse updateExpiry(@PathVariable String keyId,
                                             @RequestBody(required = false) ApiKeyExpiryRequest body,
                                             HttpServletRequest request) {
        requireAdmin(request);
        ApiKeyEntity key = apiKeyManagementService.updateExpiry(keyId,
                body == null ? null : body.getExpiresAt());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("userId", key.getUserId());
        details.put("expiresAt", key.getExpiresAt());
        auditService.record(request, "api_key.expiry.update", "API_KEY", key.getId(), details);
        return ApiKeySummaryResponse.from(key);
    }

    @PutMapping("/{keyId}/rate-limit")
    public ApiKeySummaryResponse updateRateLimit(@PathVariable String keyId,
                                                 @Valid @RequestBody ApiKeyRateLimitRequest body,
                                                 HttpServletRequest request) {
        requireAdmin(request);
        ApiKeyEntity key = apiKeyManagementService.updateRateLimit(keyId, body.getRateLimitRpm());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("userId", key.getUserId());
        details.put("rateLimitRpm", key.getRateLimitRpm());
        auditService.record(request, "api_key.rate_limit.update", "API_KEY", key.getId(), details);
        return ApiKeySummaryResponse.from(key);
    }

    private void requireAdmin(HttpServletRequest request) {
        Object attribute = request.getAttribute("relay.user");
        if (!(attribute instanceof UserEntity user)) {
            throw ApiException.unauthorized("未认证用户");
        }
        if (!"ADMIN".equalsIgnoreCase(user.getRole())) {
            throw ApiException.forbidden("需要管理员权限");
        }
    }
}
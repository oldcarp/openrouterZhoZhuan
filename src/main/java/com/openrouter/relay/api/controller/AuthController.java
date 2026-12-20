package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.ApiKeyPageResponse;
import com.openrouter.relay.api.dto.ApiKeySummaryResponse;
import com.openrouter.relay.api.dto.AuthResponse;
import com.openrouter.relay.api.dto.CreateKeyRequest;
import com.openrouter.relay.api.dto.KeyResponse;
import com.openrouter.relay.api.dto.LoginRequest;
import com.openrouter.relay.api.dto.RegisterRequest;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.auth.ApiKeyManagementService;
import com.openrouter.relay.auth.AuthResult;
import com.openrouter.relay.auth.AuthService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final ApiKeyManagementService apiKeyManagementService;
    private final ManagementAuditService auditService;

    @PostMapping("/register")
    public AuthResponse register(@Valid @RequestBody RegisterRequest request) {
        return toResponse(authService.register(request.getUsername(), request.getEmail(), request.getPassword()));
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return toResponse(authService.login(request.getUsername(), request.getPassword()));
    }

    @PostMapping("/keys")
    public KeyResponse createKey(@Valid @RequestBody CreateKeyRequest request, HttpServletRequest httpRequest) {
        UserEntity user = authenticatedUser(httpRequest);
        AuthResult result = authService.issueKey(user.getId(), request.getName(),
                request.getExpiresAt(), request.getRateLimitRpm());
        ApiKeyEntity entity = apiKeyManagementService.find(result.getApiKeyId());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", entity.getName());
        details.put("expiresAt", entity.getExpiresAt());
        details.put("rateLimitRpm", entity.getRateLimitRpm());
        auditService.record(httpRequest, "api_key.create", "API_KEY", entity.getId(), details);
        return KeyResponse.from(entity, result.getToken());
    }

    @GetMapping("/keys")
    public ApiKeyPageResponse listKeys(@RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "20") int size,
                                       HttpServletRequest httpRequest) {
        UserEntity user = authenticatedUser(httpRequest);
        Page<ApiKeyEntity> result = apiKeyManagementService.listOwned(user.getId(), page, size);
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

    @DeleteMapping("/keys/{keyId}")
    public ApiKeySummaryResponse revokeKey(@PathVariable String keyId, HttpServletRequest httpRequest) {
        UserEntity user = authenticatedUser(httpRequest);
        ApiKeyEntity revoked = apiKeyManagementService.revokeOwned(user.getId(), keyId);
        auditService.record(httpRequest, "api_key.revoke", "API_KEY", revoked.getId(),
                Map.of("enabled", false));
        return ApiKeySummaryResponse.from(revoked);
    }

    private AuthResponse toResponse(AuthResult result) {
        return AuthResponse.builder()
                .userId(result.getUserId())
                .username(result.getUsername())
                .apiKeyId(result.getApiKeyId())
                .apiKey(result.getToken())
                .build();
    }

    private UserEntity authenticatedUser(HttpServletRequest request) {
        Object user = request.getAttribute("relay.user");
        if (user instanceof UserEntity entity) {
            return entity;
        }
        throw ApiException.unauthorized("未认证用户");
    }
}
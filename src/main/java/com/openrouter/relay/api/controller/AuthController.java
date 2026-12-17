package com.openrouter.relay.api.controller;

import com.openrouter.relay.auth.AuthResult;
import com.openrouter.relay.auth.AuthService;
import com.openrouter.relay.api.dto.AuthResponse;
import com.openrouter.relay.api.dto.CreateKeyRequest;
import com.openrouter.relay.api.dto.KeyResponse;
import com.openrouter.relay.api.dto.LoginRequest;
import com.openrouter.relay.api.dto.RegisterRequest;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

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
        AuthResult result = authService.issueKey(user.getId(), request.getName());
        return KeyResponse.builder()
                .id("key-" + result.getUserId())
                .prefix(result.getToken().substring(0, Math.min(16, result.getToken().length())))
                .name(request.getName())
                .enabled(true)
                .monthlyQuota(200_000_000)
                .usedQuota(0)
                .build();
    }

    private AuthResponse toResponse(AuthResult result) {
        return AuthResponse.builder()
                .userId(result.getUserId())
                .username(result.getUsername())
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

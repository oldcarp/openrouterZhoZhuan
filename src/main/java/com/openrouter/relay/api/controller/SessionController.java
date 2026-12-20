package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.SessionResponse;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.session.SessionStore;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/v1/sessions")
@RequiredArgsConstructor
public class SessionController {

    private final SessionStore sessionStore;

    @PostMapping
    public SessionResponse create(HttpServletRequest httpRequest) {
        UserEntity user = authenticatedUser(httpRequest);
        return toResponse(sessionStore.create(user.getId(), null));
    }

    @GetMapping("/{sessionId}")
    public SessionResponse get(@PathVariable String sessionId, HttpServletRequest httpRequest) {
        UserEntity user = authenticatedUser(httpRequest);
        Session session = sessionStore.find(sessionId)
                .filter(item -> item.getUserId().equals(user.getId()))
                .orElseThrow(() -> ApiException.notFound("会话不存在"));
        return toResponse(session);
    }

    @GetMapping
    public List<SessionResponse> list(HttpServletRequest httpRequest) {
        UserEntity user = authenticatedUser(httpRequest);
        return sessionStore.list(user.getId()).stream().map(this::toResponse).toList();
    }

    private SessionResponse toResponse(Session session) {
        return SessionResponse.builder()
                .id(session.getId())
                .currentModel(session.getCurrentModel())
                .status(session.getStatus() == null ? "active" : session.getStatus())
                .messages(session.getMessages())
                .messageCount(session.getMessageCount())
                .updatedAt(session.getUpdatedAt())
                .expiresAt(session.getExpiresAt())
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

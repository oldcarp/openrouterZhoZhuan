package com.openrouter.relay.api.interceptor;

import com.github.benmanes.caffeine.cache.Cache;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

@Component
@RequiredArgsConstructor
public class RateLimitInterceptor implements HandlerInterceptor {

    private final RelayProperties properties;
    private final Cache<String, Deque<Instant>> ipWindowCache = com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(2))
            .maximumSize(10_000)
            .build();

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String clientIp = resolveClientIp(request);
        Deque<Instant> window = ipWindowCache.get(clientIp, key -> new ArrayDeque<>());
        synchronized (window) {
            Instant now = Instant.now();
            while (!window.isEmpty() && Duration.between(window.peekFirst(), now).toSeconds() >= 60) {
                window.pollFirst();
            }
            if (window.size() >= properties.getRateLimit().getIpRpm()) {
                throw ApiException.rateLimited("出口 IP 请求频率超过限制");
            }
            window.addLast(now);
        }
        return true;
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}

package com.openrouter.relay.api.interceptor;

import com.github.benmanes.caffeine.cache.Cache;
import com.openrouter.relay.config.RelayProperties;
import jakarta.servlet.http.HttpServletRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 按出口 IP 统计一分钟滑动窗口请求数。窗口过期时间略大于一分钟，
 * 避免最后一个请求在窗口恰好结束时被提前清除。
 */
public class IpRateLimitStrategy implements RateLimitStrategy {

    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final Duration CACHE_TTL = Duration.ofMinutes(2);

    private final Cache<String, Deque<Instant>> windows = com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
            .expireAfterWrite(CACHE_TTL)
            .maximumSize(10_000)
            .build();

    @Override
    public void acquire(HttpServletRequest request, RelayProperties properties) {
        int limit = properties.getRateLimit().getIpRpm();
        if (limit <= 0) {
            return;
        }
        Deque<Instant> window = windows.get(clientIp(request), key -> new ArrayDeque<>());
        synchronized (window) {
            Instant now = Instant.now();
            while (!window.isEmpty() && !WINDOW.minusSeconds(1).isNegative()
                    && Duration.between(window.peekFirst(), now).compareTo(WINDOW) >= 0) {
                window.pollFirst();
            }
            if (window.size() >= limit) {
                throw RateLimitStrategy.rejected("出口 IP 请求频率超过限制");
            }
            window.addLast(now);
        }
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}

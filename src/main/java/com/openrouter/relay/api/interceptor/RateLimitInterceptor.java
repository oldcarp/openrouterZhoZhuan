package com.openrouter.relay.api.interceptor;

import com.openrouter.relay.config.RelayProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
@RequiredArgsConstructor
public class RateLimitInterceptor implements HandlerInterceptor {

    private final RelayProperties properties;
    private final RateLimitStrategy rateLimitStrategy = new IpRateLimitStrategy();

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        rateLimitStrategy.acquire(request, properties);
        return true;
    }
}

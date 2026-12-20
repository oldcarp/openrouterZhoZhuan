package com.openrouter.relay.api.interceptor;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.model.ApiKeyEntity;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

public class RateLimitInterceptor implements HandlerInterceptor {

    private final RelayProperties properties;
    private final RelayMetrics metrics;
    private final RateLimitStrategy rateLimitStrategy;
    private final ApiKeyRateLimitStrategy apiKeyRateLimitStrategy;

    public RateLimitInterceptor(RelayProperties properties, RelayMetrics metrics) {
        this(properties, metrics, new IpRateLimitStrategy(), null);
    }

    public RateLimitInterceptor(RelayProperties properties,
                                RelayMetrics metrics,
                                RateLimitStrategy rateLimitStrategy) {
        this(properties, metrics, rateLimitStrategy, null);
    }

    public RateLimitInterceptor(RelayProperties properties,
                                RelayMetrics metrics,
                                RateLimitStrategy rateLimitStrategy,
                                ApiKeyRateLimitStrategy apiKeyRateLimitStrategy) {
        this.properties = properties;
        this.metrics = metrics;
        this.rateLimitStrategy = rateLimitStrategy;
        this.apiKeyRateLimitStrategy = apiKeyRateLimitStrategy;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getDispatcherType() != DispatcherType.REQUEST) {
            return true;
        }
        metrics.recordEntryRequest();
        try {
            rateLimitStrategy.acquire(request, properties);
            if (apiKeyRateLimitStrategy != null
                    && request.getAttribute("relay.apiKey") instanceof ApiKeyEntity apiKey) {
                apiKeyRateLimitStrategy.acquireApiKey(apiKey, properties);
            }
        } catch (ApiException exception) {
            if (exception.getStatus().value() == 429) {
                metrics.recordRateLimit();
            }
            throw exception;
        }
        return true;
    }
}
package com.openrouter.relay.api.interceptor;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 入口流量限制策略。不同实现可按全局、出口 IP、模型等维度扩展，
 * 核心调度链路不直接依赖具体限流实现。
 */
public interface RateLimitStrategy {

    void acquire(HttpServletRequest request, RelayProperties properties);

    static ApiException rejected(String message) {
        return ApiException.rateLimited(message);
    }
}

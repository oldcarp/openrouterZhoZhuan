package com.openrouter.relay.api.exception;

import org.springframework.context.annotation.Configuration;

/**
 * 统一异常处理由 {@link com.openrouter.relay.exception.GlobalExceptionHandler} 提供。
 * 该包保留为后续按 API 域拆分异常策略的扩展点。
 */
@Configuration
public class ApiExceptionHandler {
}

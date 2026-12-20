package com.openrouter.relay.exception;

import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final long retryAfterMillis;
    private final Integer upstreamStatus;

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, 0L, null);
    }

    public ApiException(HttpStatus status, String code, String message, long retryAfterMillis) {
        this(status, code, message, retryAfterMillis, null);
    }

    public ApiException(HttpStatus status, String code, String message,
                        long retryAfterMillis, Integer upstreamStatus) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfterMillis = retryAfterMillis;
        this.upstreamStatus = upstreamStatus;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public long getRetryAfterMillis() {
        return retryAfterMillis;
    }

    public Integer getUpstreamStatus() {
        return upstreamStatus;
    }

    public static ApiException badRequest(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", message);
    }

    public static ApiException unauthorized(String message) {
        return new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized", message);
    }

    public static ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, "not_found", message);
    }

    public static ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, "forbidden", message);
    }

    public static ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, "conflict", message);
    }

    public static ApiException rateLimited(String message) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", message);
    }

    public static ApiException rateLimited(String message, long retryAfterMillis) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", message, retryAfterMillis);
    }

    public static ApiException upstream(String message) {
        return new ApiException(HttpStatus.BAD_GATEWAY, "upstream_error", message);
    }

    public static ApiException unavailable(String message) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "service_unavailable", message);
    }
}
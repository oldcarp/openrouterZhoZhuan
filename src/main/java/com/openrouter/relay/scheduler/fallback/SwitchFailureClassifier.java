package com.openrouter.relay.scheduler.fallback;

import com.openrouter.relay.exception.ApiException;
import org.springframework.http.HttpStatus;

import java.util.Locale;

public final class SwitchFailureClassifier {

    private static final int MAX_ERROR_TYPE_LENGTH = 64;
    private static final int MAX_ERROR_MESSAGE_LENGTH = 500;

    private SwitchFailureClassifier() {
    }

    public static String reason(ApiException exception) {
        if (exception == null) {
            return "upstream_failure";
        }
        String code = lower(exception.getCode());
        String message = lower(exception.getMessage());
        if (isRateLimited(exception) || "rate_limited".equals(code)) {
            return "rate_limit";
        }
        if ("region_blocked".equals(code) || message.contains("region")) {
            return "region_blocked";
        }
        if ((exception.getStatus() != null
                && (exception.getStatus().isSameCodeAs(HttpStatus.REQUEST_TIMEOUT)
                || exception.getStatus().isSameCodeAs(HttpStatus.GATEWAY_TIMEOUT)))
                || message.contains("超时") || message.contains("timeout")) {
            return "timeout";
        }
        return "upstream_failure";
    }

    public static Integer upstreamStatus(ApiException exception) {
        if (exception == null) {
            return null;
        }
        if (exception.getUpstreamStatus() != null) {
            return exception.getUpstreamStatus();
        }
        return exception.getStatus() == null ? null : exception.getStatus().value();
    }

    public static String errorType(ApiException exception) {
        return exception == null ? null : truncate(exception.getCode(), MAX_ERROR_TYPE_LENGTH);
    }

    public static String errorMessage(ApiException exception) {
        return exception == null ? null : truncate(exception.getMessage(), MAX_ERROR_MESSAGE_LENGTH);
    }

    private static boolean isRateLimited(ApiException exception) {
        return exception.getStatus() != null
                && exception.getStatus().isSameCodeAs(HttpStatus.TOO_MANY_REQUESTS);
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim().replaceAll("\\s+", " ");
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }
}
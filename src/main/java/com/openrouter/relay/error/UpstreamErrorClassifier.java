package com.openrouter.relay.error;

import com.openrouter.relay.exception.ApiException;
import org.springframework.http.HttpStatus;

public class UpstreamErrorClassifier {

    public UpstreamError classify(int status, String body) {
        String normalized = body == null ? "" : body.toLowerCase();
        if (status == 429 || normalized.contains("rate limit") || normalized.contains("rate_limit")) {
            return new UpstreamError(status, UpstreamErrorType.RATE_LIMITED, "上游限流");
        }
        if (status == 403 && (normalized.contains("not available in your region")
                || normalized.contains("region") || normalized.contains("geo"))) {
            return new UpstreamError(status, UpstreamErrorType.REGION_BLOCKED, "模型区域限制");
        }
        if (status == 403) {
            return new UpstreamError(status, UpstreamErrorType.INVALID_REQUEST, "上游拒绝请求");
        }
        if (status == 401) {
            return new UpstreamError(status, UpstreamErrorType.AUTH, "上游鉴权失败");
        }
        if (status == 400) {
            return new UpstreamError(status, UpstreamErrorType.INVALID_REQUEST, "上游请求无效");
        }
        if (status == 408 || status == 504) {
            return new UpstreamError(status, UpstreamErrorType.TIMEOUT, "上游超时");
        }
        return new UpstreamError(status, UpstreamErrorType.UNKNOWN, "上游异常");
    }

    public ApiException toApiException(UpstreamError error) {
        return switch (error.getType()) {
            case RATE_LIMITED -> ApiException.rateLimited(error.getMessage(), error.getRetryAfterMillis());
            case REGION_BLOCKED -> new ApiException(HttpStatus.FORBIDDEN, "region_blocked", error.getMessage());
            case AUTH -> ApiException.unauthorized(error.getMessage());
            case INVALID_REQUEST -> ApiException.badRequest(error.getMessage());
            case TIMEOUT -> ApiException.upstream("上游处理超时");
            case CONNECTION -> ApiException.upstream("上游连接失败");
            case UNKNOWN -> ApiException.upstream("上游异常: " + error.getStatus());
        };
    }
}
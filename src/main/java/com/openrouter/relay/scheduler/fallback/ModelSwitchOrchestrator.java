package com.openrouter.relay.scheduler.fallback;

import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.metrics.RelayMetrics;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@RequiredArgsConstructor
public class ModelSwitchOrchestrator {

    private static final int MAX_ATTEMPTS = 5;
    private static final int MAX_RATE_LIMIT_RETRIES = 3;
    private static final long RATE_LIMIT_BACKOFF_MILLIS = 30_000L;

    private final ProviderAdapter providerAdapter;
    private final ModelRegistry modelRegistry;
    private final RelayMetrics metrics;
    private final SwitchRecorder switchRecorder;
    private final RelayMetrics switchMetrics;

    public ChatResponse execute(ChatRequest request, List<ModelInfo> fallbacks, String sessionId) {
        List<ModelInfo> attempts = new ArrayList<>();
        for (ModelInfo model : fallbacks) {
            if (attempts.size() >= MAX_ATTEMPTS
                    || !model.isEnabled()
                    || inRateLimitCooldown(model)) {
                continue;
            }
            attempts.add(model);
            int rateLimitRetries = 0;
            while (true) {
                try {
                    ChatResponse response = providerAdapter.chat(model, request);
                    modelRegistry.clearRateLimit(model.getId());
                    if (!Boolean.TRUE.equals(response.getXRelay().getSwitched())) {
                        response.getXRelay().setSwitched(attempts.size() > 1);
                    }
                    if (attempts.size() > 1) {
                        metrics.recordSwitch(attempts.get(0).getId(), model.getId());
                        switchMetrics.recordSwitchReason("upstream_failure");
                        switchRecorder.record(sessionId, attempts.get(0).getId(), model.getId(), "upstream_failure");
                    }
                    return response;
                } catch (ApiException exception) {
                    if (isNonRetryable(exception)) {
                        throw exception;
                    }
                    if (isRateLimited(exception) && rateLimitRetries < MAX_RATE_LIMIT_RETRIES && rateLimitRetries == 0) {
                        rateLimitRetries++;
                        markRateLimited(model, exception);
                        switchMetrics.recordRateLimitCooldown(model.getId());
                        switchMetrics.recordUpstreamBackoff(model.getId());
                        backoff(exception);
                        continue;
                    }
                    modelRegistry.updateHealth(model.getId(), 0.0D);
                    break;
                }
            }
        }
        throw ApiException.unavailable("鍏ㄩ儴鍊欓€夊賖璐规ā鍨嬩簲涓嶅彲鐢?");
    }

    private boolean inRateLimitCooldown(ModelInfo model) {
        LocalDateTime rateLimitedUntil = model.getRateLimitedUntil();
        return rateLimitedUntil != null && rateLimitedUntil.isAfter(LocalDateTime.now());
    }

    private void markRateLimited(ModelInfo model, ApiException exception) {
        LocalDateTime rateLimitedUntil = LocalDateTime.now().plusNanos(Math.max(exception.getRetryAfterMillis(),
                RATE_LIMIT_BACKOFF_MILLIS) * 1_000_000L);
        modelRegistry.updateRateLimit(model.getId(), rateLimitedUntil);
    }

    private boolean isRateLimited(ApiException exception) {
        return exception.getStatus().isSameCodeAs(HttpStatus.TOO_MANY_REQUESTS);
    }

    private boolean isNonRetryable(ApiException exception) {
        return exception.getStatus().is4xxClientError() && !isRateLimited(exception);
    }

    private void backoff(ApiException exception) {
        long delay = exception.getRetryAfterMillis() > 0
                ? exception.getRetryAfterMillis()
                : RATE_LIMIT_BACKOFF_MILLIS;
        try {
            Thread.sleep(delay);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}

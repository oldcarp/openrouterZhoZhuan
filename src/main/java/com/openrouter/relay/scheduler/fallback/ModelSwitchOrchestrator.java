package com.openrouter.relay.scheduler.fallback;

import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ContextTrimmer;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.metrics.RelayMetrics;
import org.springframework.http.HttpStatus;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

public class ModelSwitchOrchestrator {

    private static final int MAX_ATTEMPTS = 5;
    private static final int MAX_RATE_LIMIT_RETRIES = 3;
    private static final long RATE_LIMIT_BACKOFF_MILLIS = 30_000L;

    private final ProviderAdapter providerAdapter;
    private final ModelRegistry modelRegistry;
    private final RelayMetrics metrics;
    private final SwitchRecorder switchRecorder;
    private final RelayMetrics switchMetrics;
    private final ContextTrimmer contextTrimmer;
    private final int maxMessages;
    private final int recentMessages;

    public ModelSwitchOrchestrator(ProviderAdapter providerAdapter,
                                   ModelRegistry modelRegistry,
                                   RelayMetrics metrics,
                                   SwitchRecorder switchRecorder,
                                   RelayMetrics switchMetrics) {
        this(providerAdapter, modelRegistry, metrics, switchRecorder, switchMetrics, null, 0, 0);
    }

    public ModelSwitchOrchestrator(ProviderAdapter providerAdapter,
                                   ModelRegistry modelRegistry,
                                   RelayMetrics metrics,
                                   SwitchRecorder switchRecorder,
                                   RelayMetrics switchMetrics,
                                   ContextTrimmer contextTrimmer,
                                   int maxMessages,
                                   int recentMessages) {
        this.providerAdapter = providerAdapter;
        this.modelRegistry = modelRegistry;
        this.metrics = metrics;
        this.switchRecorder = switchRecorder;
        this.switchMetrics = switchMetrics;
        this.contextTrimmer = contextTrimmer;
        this.maxMessages = maxMessages;
        this.recentMessages = recentMessages;
    }

    public ChatResponse execute(ChatRequest request, List<ModelInfo> fallbacks, String sessionId) {
        return execute(request, fallbacks, sessionId, null, null);
    }

    public ChatResponse execute(ChatRequest request, List<ModelInfo> fallbacks, String sessionId,
                                String apiKeyId, String userId) {
        List<ModelInfo> attempts = new ArrayList<>();
        ApiException lastError = null;
        long totalBackoffMillis = 0L;
        int totalRetryCount = 0;
        for (ModelInfo model : fallbacks) {
            if (attempts.size() >= MAX_ATTEMPTS
                    || !model.isEnabled()
                    || inRateLimitCooldown(model)) {
                continue;
            }
            attempts.add(model);
            ChatRequest attemptRequest = requestForModel(request, model);
            int rateLimitRetries = 0;
            while (true) {
                try {
                    ChatResponse response = providerAdapter.chat(model, attemptRequest);
                    metrics.recordUpstreamAttempt(model.getId(), true);
                    modelRegistry.clearRateLimit(model.getId());
                    if (!Boolean.TRUE.equals(response.getXRelay().getSwitched())) {
                        response.getXRelay().setSwitched(attempts.size() > 1);
                    }
                    if (attempts.size() > 1) {
                        recordSwitch(attempts.get(0), model, sessionId, lastError,
                                totalBackoffMillis, totalRetryCount, apiKeyId, userId);
                    }
                    return response;
                } catch (ApiException exception) {
                    lastError = exception;
                    metrics.recordUpstreamAttempt(model.getId(), false);
                    if (isNonRetryable(exception)) {
                        throw exception;
                    }
                    if (isRateLimited(exception) && rateLimitRetries < MAX_RATE_LIMIT_RETRIES && rateLimitRetries == 0) {
                        rateLimitRetries++;
                        totalRetryCount++;
                        totalBackoffMillis += backoffMillis(exception);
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
        throw ApiException.unavailable("全部候选免费模型均不可用");
    }

    private void recordSwitch(ModelInfo from, ModelInfo to, String sessionId,
                              ApiException lastError, long totalBackoffMillis, int totalRetryCount,
                              String apiKeyId, String userId) {
        String reason = SwitchFailureClassifier.reason(lastError);
        metrics.recordSwitch(from.getId(), to.getId());
        switchMetrics.recordSwitchReason(reason);
        switchRecorder.record(new SwitchRecord(
                null,
                LocalDateTime.now(),
                sessionId,
                from.getId(),
                to.getId(),
                reason,
                "success",
                userId,
                apiKeyId,
                SwitchFailureClassifier.upstreamStatus(lastError),
                SwitchFailureClassifier.errorType(lastError),
                SwitchFailureClassifier.errorMessage(lastError),
                totalBackoffMillis,
                totalRetryCount
        ));
    }

    private ChatRequest requestForModel(ChatRequest request, ModelInfo model) {
        if (contextTrimmer == null) {
            return request;
        }
        return ChatRequest.builder()
                .model(request.getModel())
                .messages(contextTrimmer.trim(request.getMessages(), model.getContextLength(),
                        maxMessages, recentMessages))
                .sessionId(request.getSessionId())
                .modality(request.getModality())
                .maxTokens(request.getMaxTokens())
                .priority(request.getPriority())
                .weight(request.getWeight())
                .temperature(request.getTemperature())
                .tools(request.getTools())
                .stream(request.getStream())
                .metadata(request.getMetadata())
                .calibrationExperimentId(request.getCalibrationExperimentId())
                .calibrationExperimentVariant(request.getCalibrationExperimentVariant())
                .build();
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
        if (!exception.getStatus().is4xxClientError() || isRateLimited(exception)) {
            return false;
        }
        return !"region_blocked".equalsIgnoreCase(exception.getCode());
    }

    private long backoffMillis(ApiException exception) {
        return exception.getRetryAfterMillis() > 0
                ? exception.getRetryAfterMillis()
                : RATE_LIMIT_BACKOFF_MILLIS;
    }

    private void backoff(ApiException exception) {
        try {
            Thread.sleep(backoffMillis(exception));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
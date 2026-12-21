package com.openrouter.relay.scheduler.stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.adapter.stream.StreamChunk;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ContextTrimmer;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.scheduler.fallback.SwitchFailureClassifier;
import com.openrouter.relay.scheduler.fallback.SwitchRecord;
import com.openrouter.relay.scheduler.fallback.SwitchRecorder;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
public class StreamModelSwitchOrchestrator {

    private static final int MAX_ATTEMPTS = 5;
    private static final int MAX_RATE_LIMIT_RETRIES = 3;
    private static final long RATE_LIMIT_BACKOFF_MILLIS = 30_000L;
    private static final int MAX_TRACKED_CONTENT_CHARS = 32_000;

    private final ProviderAdapter providerAdapter;
    private final ModelRegistry modelRegistry;
    private final RelayMetrics metrics;
    private final SwitchRecorder switchRecorder;
    private final ObjectMapper objectMapper;
    private final ContextTrimmer contextTrimmer;
    private final int maxMessages;
    private final int recentMessages;
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "relay-stream-switch");
        thread.setDaemon(true);
        return thread;
    });

    public StreamModelSwitchOrchestrator(ProviderAdapter providerAdapter,
                                          ModelRegistry modelRegistry,
                                          RelayMetrics metrics,
                                          SwitchRecorder switchRecorder,
                                          ObjectMapper objectMapper) {
        this(providerAdapter, modelRegistry, metrics, switchRecorder, objectMapper, null, 0, 0);
    }

    public StreamModelSwitchOrchestrator(ProviderAdapter providerAdapter,
                                          ModelRegistry modelRegistry,
                                          RelayMetrics metrics,
                                          SwitchRecorder switchRecorder,
                                          ObjectMapper objectMapper,
                                          ContextTrimmer contextTrimmer,
                                          int maxMessages,
                                          int recentMessages) {
        this.providerAdapter = providerAdapter;
        this.modelRegistry = modelRegistry;
        this.metrics = metrics;
        this.switchRecorder = switchRecorder;
        this.objectMapper = objectMapper;
        this.contextTrimmer = contextTrimmer;
        this.maxMessages = maxMessages;
        this.recentMessages = recentMessages;
    }

    public SseEmitter execute(ChatRequest request, List<ModelInfo> candidates,
                              String sessionId, String modelPool, boolean translated,
                              long timeoutMillis, RelayStreamListener relayListener) {
        return execute(request, candidates, sessionId, modelPool, translated,
                timeoutMillis, relayListener, null, null);
    }

    public SseEmitter execute(ChatRequest request, List<ModelInfo> candidates,
                              String sessionId, String modelPool, boolean translated,
                              long timeoutMillis, RelayStreamListener relayListener,
                              String apiKeyId, String userId) {
        SseEmitter emitter = new SseEmitter(timeoutMillis);
        List<ModelInfo> attempts = new ArrayList<>();
        executor.execute(() -> {
            try {
                run(request, candidates, attempts, emitter, sessionId, modelPool, translated,
                        relayListener, apiKeyId, userId);
            } catch (Throwable throwable) {
                log.error("stream switch orchestrator failed, models={}",
                        candidates.stream().map(ModelInfo::getId).toList(), throwable);
                try {
                    emitter.completeWithError(throwable);
                } catch (Exception ignored) {
                    // 客户端可能已断开。
                }
            }
        });
        return emitter;
    }

    private void run(ChatRequest request, List<ModelInfo> candidates, List<ModelInfo> attempts,
                     SseEmitter emitter, String sessionId, String modelPool, boolean translated,
                     RelayStreamListener relayListener, String apiKeyId, String userId) {
        UpstreamEventListener listener = new UpstreamEventListener(emitter, relayListener);
        ApiException lastError = null;
        long totalBackoffMillis = 0L;
        int totalRetryCount = 0;
        for (ModelInfo model : candidates) {
            if (attempts.size() >= MAX_ATTEMPTS || !model.isEnabled() || inRateLimitCooldown(model)) {
                continue;
            }
            attempts.add(model);
            ChatRequest attemptRequest = requestForModel(request, model);
            int rateLimitRetries = 0;
            while (true) {
                try {
                    boolean switched = attempts.size() > 1;
                    listener.configure(sessionId, modelPool, model.getId(), switched, translated);
                    providerAdapter.stream(model, attemptRequest, listener);
                    if (!listener.started()) {
                        throw ApiException.upstream("上游未返回有效流式数据");
                    }
                    metrics.recordUpstreamAttempt(model.getId(), true);
                    if (switched) {
                        recordSwitch(attempts.get(0), model, sessionId, lastError,
                                totalBackoffMillis, totalRetryCount, apiKeyId, userId);
                    }
                    modelRegistry.clearRateLimit(model.getId());
                    return;
                } catch (ApiException exception) {
                    lastError = exception;
                    if (listener.started()) {
                        return;
                    }
                    metrics.recordUpstreamAttempt(model.getId(), false);
                    if (isNonRetryable(exception)) {
                        break;
                    }
                    if (isRateLimited(exception) && rateLimitRetries < MAX_RATE_LIMIT_RETRIES
                            && rateLimitRetries == 0) {
                        rateLimitRetries++;
                        totalRetryCount++;
                        totalBackoffMillis += backoffMillis(exception);
                        markRateLimited(model, exception);
                        metrics.recordRateLimitCooldown(model.getId());
                        metrics.recordUpstreamBackoff(model.getId());
                        backoff(exception);
                        continue;
                    }
                    updateHealthSafely(model);
                    break;
                } catch (Exception exception) {
                    if (listener.started()) {
                        return;
                    }
                    metrics.recordUpstreamAttempt(model.getId(), false);
                    log.warn("stream upstream failed before first data, model={}", model.getId(), exception);
                    updateHealthSafely(model);
                    lastError = ApiException.upstream("上游流式请求失败");
                    break;
                }
            }
        }
        metrics.recordChat(candidates.isEmpty() ? "stream" : candidates.get(0).getId(), false);
        finishWithError(emitter, lastError == null
                ? ApiException.unavailable("全部流式备选模型不可用") : lastError, relayListener);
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

    private void recordSwitch(ModelInfo from, ModelInfo to, String sessionId,
                              ApiException lastError, long totalBackoffMillis, int totalRetryCount,
                              String apiKeyId, String userId) {
        String reason = SwitchFailureClassifier.reason(lastError);
        metrics.recordSwitch(from.getId(), to.getId());
        metrics.recordSwitchReason(reason);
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

    private void finishWithError(SseEmitter emitter, ApiException exception,
                                 RelayStreamListener relayListener) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            ObjectNode detail = root.putObject("error");
            detail.put("message", exception.getMessage());
            detail.put("type", exception.getCode());
            emitter.send(SseEmitter.event().data(root.toString(), MediaType.APPLICATION_JSON));
            emitter.complete();
        } catch (Exception sendError) {
            try {
                emitter.completeWithError(exception);
            } catch (Exception ignored) {
                // 客户端可能已断开。
            }
        } finally {
            if (relayListener != null) {
                relayListener.closeUpstreamSlot();
            }
        }
    }

    private boolean inRateLimitCooldown(ModelInfo model) {
        return model.getRateLimitedUntil() != null
                && model.getRateLimitedUntil().isAfter(LocalDateTime.now());
    }

    private void markRateLimited(ModelInfo model, ApiException exception) {
        long delay = Math.max(exception.getRetryAfterMillis(), RATE_LIMIT_BACKOFF_MILLIS);
        modelRegistry.updateRateLimit(model.getId(), LocalDateTime.now().plusNanos(delay * 1_000_000L));
    }

    private boolean isRateLimited(ApiException exception) {
        return exception.getStatus().isSameCodeAs(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS);
    }

    private boolean isNonRetryable(ApiException exception) {
        return exception.getStatus().is4xxClientError() && !isRateLimited(exception);
    }

    private long backoffMillis(ApiException exception) {
        return exception.getRetryAfterMillis() > 0
                ? exception.getRetryAfterMillis() : RATE_LIMIT_BACKOFF_MILLIS;
    }

    private void backoff(ApiException exception) {
        try {
            Thread.sleep(backoffMillis(exception));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void updateHealthSafely(ModelInfo model) {
        try {
            modelRegistry.updateHealth(model.getId(), 0.0D);
        } catch (Exception ignored) {
            // 测试或无持久化场景下不阻断流式切换。
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    public final class UpstreamEventListener {
        private final SseEmitter emitter;
        private final RelayStreamListener relayListener;
        private final AtomicBoolean started = new AtomicBoolean();
        private final AtomicBoolean emitterDone = new AtomicBoolean();
        private final AtomicBoolean finishNotified = new AtomicBoolean();
        private final StringBuilder answer = new StringBuilder();
        private final StringBuilder reasoning = new StringBuilder();
        private String sessionId;
        private String modelPool;
        private String modelUsed;
        private String upstreamModel;
        private boolean switched;
        private boolean translated;
        private boolean usageReported;
        private StreamChunk.Usage usage;
        private Integer quotaUsed;
        private Integer quotaLimit;

        public UpstreamEventListener(SseEmitter emitter, RelayStreamListener relayListener) {
            this.emitter = emitter;
            this.relayListener = relayListener;
        }

        public void configure(String sessionId, String modelPool, String modelUsed,
                              boolean switched, boolean translated) {
            this.sessionId = sessionId;
            this.modelPool = modelPool;
            this.modelUsed = modelUsed;
            this.switched = switched;
            this.translated = translated;
            if (!started.get()) {
                this.upstreamModel = null;
                this.usageReported = false;
                this.usage = null;
                this.quotaUsed = null;
                this.quotaLimit = null;
                this.answer.setLength(0);
                this.reasoning.setLength(0);
            }
        }

        public boolean started() {
            return started.get();
        }

        public SseEmitter emitter() {
            return emitter;
        }

        public void onRawData(String data) throws IOException {
            started.set(true);
            String outgoing = data;
            try {
                JsonNode root = objectMapper.readTree(data);
                if (root != null && root.isObject()) {
                    ObjectNode node = (ObjectNode) root;
                    updateTracking(node);
                    node.set("x_relay", buildXRelay());
                    outgoing = objectMapper.writeValueAsString(node);
                }
            } catch (Exception parseError) {
                log.debug("stream data is not json, forwarding raw payload");
            }
            emitter.send(SseEmitter.event().data(outgoing, MediaType.APPLICATION_JSON));
        }

        public void onComment(String comment) throws IOException {
            if (comment == null || comment.isBlank()) {
                return;
            }
            emitter.send(SseEmitter.event().comment(comment));
        }

        public void complete() {
            if (!emitterDone.compareAndSet(false, true)) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().data("[DONE]", MediaType.TEXT_PLAIN));
                notifyFinish();
                emitter.complete();
            } catch (Exception exception) {
                notifyFinish();
                try {
                    emitter.completeWithError(exception);
                } catch (Exception ignored) {
                    // 客户端可能已断开。
                }
            } finally {
                notifyFinish();
            }
        }

        public void fail(Throwable error) {
            if (!emitterDone.compareAndSet(false, true)) {
                return;
            }
            try {
                if (started.get()) {
                    ObjectNode root = objectMapper.createObjectNode();
                    ObjectNode detail = root.putObject("error");
                    detail.put("message", error.getMessage() == null ? "上游流式读取失败" : error.getMessage());
                    detail.put("type", "upstream_error");
                    emitter.send(SseEmitter.event().data(root.toString(), MediaType.APPLICATION_JSON));
                    notifyFinish();
                    emitter.complete();
                } else {
                    notifyFinish();
                    emitter.completeWithError(error);
                }
            } catch (Exception sendError) {
                notifyFinish();
                try {
                    emitter.completeWithError(error);
                } catch (Exception ignored) {
                    // 客户端可能已断开。
                }
            } finally {
                notifyFinish();
            }
        }

        private void updateTracking(JsonNode root) {
            if (root.path("model").isTextual()) {
                upstreamModel = root.path("model").asText();
                if (modelUsed == null) {
                    modelUsed = upstreamModel;
                }
            }
            JsonNode usageNode = root.path("usage");
            if (usageNode.isObject()) {
                usage = StreamChunk.Usage.builder()
                        .promptTokens(usageNode.path("prompt_tokens").asInt(0))
                        .completionTokens(usageNode.path("completion_tokens").asInt(0))
                        .totalTokens(usageNode.path("total_tokens").asInt(0))
                        .build();
                if (relayListener != null && modelUsed != null && !usageReported
                        && usage.getTotalTokens() != null && usage.getTotalTokens() > 0) {
                    usageReported = true;
                    QuotaSnapshot snapshot = relayListener.recordUsage(modelUsed, usage);
                    if (snapshot != null) {
                        quotaUsed = snapshot.getUsed();
                        quotaLimit = snapshot.getLimit();
                    }
                }
            }
            JsonNode choices = root.path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                JsonNode delta = choices.get(0).path("delta");
                if (delta.isObject()) {
                    appendLimited(answer, delta.path("content"));
                    appendLimited(reasoning, delta.path("reasoning_content"));
                    appendLimited(reasoning, delta.path("reasoning"));
                }
            }
        }

        private void appendLimited(StringBuilder target, JsonNode value) {
            if (value == null || !value.isTextual() || target.length() >= MAX_TRACKED_CONTENT_CHARS) {
                return;
            }
            String text = value.asText();
            if (text.isEmpty()) {
                return;
            }
            int remaining = MAX_TRACKED_CONTENT_CHARS - target.length();
            target.append(text, 0, Math.min(text.length(), remaining));
        }

        private ObjectNode buildXRelay() {
            ObjectNode relay = objectMapper.createObjectNode();
            relay.put("session_id", sessionId);
            relay.put("model_pool", modelPool);
            relay.put("model_used", modelUsed != null ? modelUsed : upstreamModel);
            relay.put("upstream_model", upstreamModel != null ? upstreamModel : modelUsed);
            relay.put("switched", switched);
            relay.put("translated", translated);
            if (quotaUsed != null) {
                relay.put("quota_used", quotaUsed);
            }
            if (quotaLimit != null) {
                relay.put("quota_limit", quotaLimit);
            }
            return relay;
        }

        private void notifyFinish() {
            if (relayListener == null || !finishNotified.compareAndSet(false, true)) {
                return;
            }
            if (!started.get()) {
                relayListener.closeUpstreamSlot();
                return;
            }
            String content = answer.length() > 0 ? answer.toString() : reasoning.toString();
            relayListener.finish(sessionId, modelUsed, upstreamModel, usage, content);
        }
    }

    public interface RelayStreamListener {
        QuotaSnapshot recordUsage(String modelId, StreamChunk.Usage usage);

        void finish(String sessionId, String modelId, String upstreamModel, StreamChunk.Usage usage, String content);

        void closeUpstreamSlot();
    }

    public static final class QuotaSnapshot {
        private final Integer used;
        private final Integer limit;

        public QuotaSnapshot(Integer used, Integer limit) {
            this.used = used;
            this.limit = limit;
        }

        public Integer getUsed() {
            return used;
        }

        public Integer getLimit() {
            return limit;
        }
    }
}

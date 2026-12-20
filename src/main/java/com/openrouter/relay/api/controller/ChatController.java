package com.openrouter.relay.api.controller;

import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.adapter.stream.StreamChunk;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ContextTrimmer;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModalityDetector;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.ModelTier;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.VisionTranslator;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.router.ModelRouter;
import com.openrouter.relay.scheduler.ModelScheduler;
import com.openrouter.relay.scheduler.UpstreamRequestGate;
import com.openrouter.relay.scheduler.fallback.ModelSwitchOrchestrator;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator.UpstreamEventListener;
import com.openrouter.relay.session.SessionStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@RestController
@RequestMapping("/v1/chat")
public class ChatController {

    private final ModelRouter modelRouter;
    private final ModelScheduler modelScheduler;
    private final ModelRegistry modelRegistry;
    private final ProviderAdapter providerAdapter;
    private final SessionStore sessionStore;
    private final QuotaLedger quotaLedger;
    private final RelayMetrics metrics;
    private final ModelSwitchOrchestrator switchOrchestrator;
    private final StreamModelSwitchOrchestrator streamSwitchOrchestrator;
    private final UpstreamRequestGate upstreamRequestGate;
    private final ModalityDetector modalityDetector = new ModalityDetector();
    private final ContextTrimmer contextTrimmer = new ContextTrimmer();

    @Value("${relay.session.max-messages:40}")
    private int sessionMaxMessages;

    @Value("${relay.context.recent-messages:10}")
    private int recentMessages;

    @Value("${relay.stream.timeout-millis:300000}")
    private long streamTimeoutMillis;

    public ChatController(ModelRouter modelRouter,
                          ModelScheduler modelScheduler,
                          ModelRegistry modelRegistry,
                          ProviderAdapter providerAdapter,
                          SessionStore sessionStore,
                          QuotaLedger quotaLedger,
                          RelayMetrics metrics,
                          ModelSwitchOrchestrator switchOrchestrator,
                          StreamModelSwitchOrchestrator streamSwitchOrchestrator,
                          UpstreamRequestGate upstreamRequestGate) {
        this.modelRouter = modelRouter;
        this.modelScheduler = modelScheduler;
        this.modelRegistry = modelRegistry;
        this.providerAdapter = providerAdapter;
        this.sessionStore = sessionStore;
        this.quotaLedger = quotaLedger;
        this.metrics = metrics;
        this.switchOrchestrator = switchOrchestrator;
        this.streamSwitchOrchestrator = streamSwitchOrchestrator;
        this.upstreamRequestGate = upstreamRequestGate;
    }

    private StreamModelSwitchOrchestrator.UpstreamEventListener upstreamEventListener(SseEmitter emitter,
                                                                                        StreamModelSwitchOrchestrator.RelayStreamListener relayListener) {
        return streamSwitchOrchestrator.new UpstreamEventListener(emitter, relayListener);
    }

    @PostMapping("/completions")
    public Object completions(@RequestBody ChatRequest request, HttpServletRequest httpRequest,
                             HttpServletResponse httpResponse) {
        ApiKeyEntity apiKey = authenticatedApiKey(httpRequest);
        UserEntity user = authenticatedUser(httpRequest);
        if (request.getMessages() == null || request.getMessages().isEmpty()) {
            throw ApiException.badRequest("messages 不能为空");
        }
        if (Boolean.TRUE.equals(request.getStream())) {
            httpResponse.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
            httpResponse.setCharacterEncoding("UTF-8");
            return handleStream(request, apiKey, user);
        }
        return handleNonStream(request, apiKey, user);
    }

    private ChatResponse handleNonStream(ChatRequest request, ApiKeyEntity apiKey, UserEntity user) {
        String requested = request.getModel();
        if (requested != null && !requested.isBlank() && !"auto".equalsIgnoreCase(requested)) {
            String sessionId = resolveSessionId(request, user, apiKey);
            request.setSessionId(sessionId);
            ModelInfo routed = modelRouter.route(request);
            ChatResponse response;
            AutoCloseable upstreamSlot = upstreamRequestGate.acquire();
            try {
                response = providerAdapter.chat(routed, request);
                response.getXRelay().setSessionId(sessionId);
                response.getXRelay().setModelPool(routed.getModality());
                response.getXRelay().setSwitched(false);
                recordUsage(apiKey, requested, response);
                return response;
            } finally {
                closeSlot(upstreamSlot);
            }
        }

        String modality = modalityDetector.detect(request.getMessages(), request.getModality());
        request.setModality(modality);
        if ("vision".equals(modality) && !hasHighTierVisionModel()
                && VisionTranslator.needsTranslation(request.getMessages())) {
            return handleVisionTranslatedRequest(request, apiKey, user);
        }

        ChatResponse response = executeNonStreamWithFallback(request, apiKey, user, modality, false);
        response.getXRelay().setSessionId(request.getSessionId());
        response.getXRelay().setModelPool(modality);
        recordUsage(apiKey, response.getModel(), response);
        return response;
    }

    private ChatResponse executeNonStreamWithFallback(ChatRequest request, ApiKeyEntity apiKey, UserEntity user,
                                                      String modality, boolean translated) {
        Long context = modelRegistry.listByPool(modality).stream()
                .map(ModelInfo::getContextLength)
                .filter(Objects::nonNull)
                .max(Long::compare)
                .orElse(null);
        List<Message> trimmed = contextTrimmer.trim(request.getMessages(), context, sessionMaxMessages, recentMessages);
        request.setMessages(trimmed);

        int tokenEstimate = estimateTokens(trimmed);
        ModelInfo model = modelScheduler.choose(modality, apiKey.getId(), tokenEstimate,
                parsePriority(request.getPriority()), parseWeight(request.getWeight()));
        List<ModelInfo> candidates = modelRegistry.listByPool(modality).stream()
                .filter(ModelInfo::isEnabled)
                .filter(item -> item.getHealthScore() != null && item.getHealthScore() >= 0)
                .toList();
        String sessionId = resolveSessionId(request, user, apiKey);
        request.setSessionId(sessionId);
        if (!trimmed.isEmpty()) {
            sessionStore.append(sessionId, trimmed.get(trimmed.size() - 1), model.getId());
        }

        ChatResponse response;
        AutoCloseable upstreamSlot = upstreamRequestGate.acquire();
        try {
            response = switchOrchestrator.execute(request, candidates, sessionId);
        } finally {
            closeSlot(upstreamSlot);
        }
        if (translated) {
            response.getXRelay().setTranslated(true);
        }
        return response;
    }

    private SseEmitter handleStream(ChatRequest request, ApiKeyEntity apiKey, UserEntity user) {
        if (request.getModel() != null && !request.getModel().isBlank()
                && !"auto".equalsIgnoreCase(request.getModel())) {
            return handleRequestedModelStream(request, apiKey, user);
        }

        String modality = modalityDetector.detect(request.getMessages(), request.getModality());
        request.setModality(modality);
        if ("vision".equals(modality) && !hasHighTierVisionModel()
                && VisionTranslator.needsTranslation(request.getMessages())) {
            return handleVisionStream(request, apiKey, user);
        }

        Long context = modelRegistry.listByPool(modality).stream()
                .map(ModelInfo::getContextLength)
                .filter(Objects::nonNull)
                .max(Long::compare)
                .orElse(null);
        List<Message> trimmed = contextTrimmer.trim(request.getMessages(), context, sessionMaxMessages, recentMessages);
        request.setMessages(trimmed);

        int tokenEstimate = estimateTokens(trimmed);
        ModelInfo scheduled = modelScheduler.choose(modality, apiKey.getId(), tokenEstimate,
                parsePriority(request.getPriority()), parseWeight(request.getWeight()));
        List<ModelInfo> candidates = modelRegistry.listByPool(modality).stream()
                .filter(ModelInfo::isEnabled)
                .filter(item -> item.getHealthScore() != null && item.getHealthScore() >= 0)
                .toList();
        String sessionId = resolveSessionId(request, user, apiKey);
        request.setSessionId(sessionId);
        if (!trimmed.isEmpty() && scheduled != null) {
            sessionStore.append(sessionId, trimmed.get(trimmed.size() - 1), scheduled.getId());
        }
        AutoCloseable upstreamSlot = upstreamRequestGate.acquire();
        RelayStreamListener listener = new RelayStreamListener(apiKey, sessionId, upstreamSlot);
        SseEmitter emitter;
        try {
            emitter = streamSwitchOrchestrator.execute(request, candidates, sessionId, modality, false,
                    streamTimeoutMillis, listener);
        } catch (RuntimeException exception) {
            listener.closeUpstreamSlot();
            throw exception;
        }
        RelayStream stream = new RelayStream(emitter, listener);
        stream.attach();
        return emitter;
    }

    private SseEmitter handleRequestedModelStream(ChatRequest request, ApiKeyEntity apiKey, UserEntity user) {
        String requested = request.getModel();
        String sessionId = resolveSessionId(request, user, apiKey);
        request.setSessionId(sessionId);
        ModelInfo routed = modelRouter.route(request);
        AutoCloseable upstreamSlot = upstreamRequestGate.acquire();
        RelayStreamListener listener = new RelayStreamListener(apiKey, sessionId, upstreamSlot);
        SseEmitter emitter = new SseEmitter(streamTimeoutMillis);
        UpstreamEventListener upstreamListener = upstreamEventListener(emitter, listener);
        upstreamListener.configure(sessionId, routed.getModality(), routed.getId(), false, false);
        try {
            providerAdapter.stream(routed, request, upstreamListener);
        } catch (Exception exception) {
            listener.closeUpstreamSlot();
            log.warn("requested stream failed, model={}", routed.getId(), exception);
            throw exception instanceof ApiException apiException
                    ? apiException
                    : ApiException.upstream("上游流式请求失败");
        }
        if (request.getMessages() != null && !request.getMessages().isEmpty()) {
            sessionStore.append(sessionId, request.getMessages().get(request.getMessages().size() - 1), routed.getId());
        }
        RelayStream stream = new RelayStream(emitter, listener);
        stream.attach();
        return emitter;
    }

    private SseEmitter handleVisionStream(ChatRequest request, ApiKeyEntity apiKey, UserEntity user) {
        log.info("vision-translate stream path, messages={}", request.getMessages().size());
        List<ModelInfo> visionCandidates = chooseVisionTranslatorCandidates(apiKey.getId(), request.getMessages());
        ChatResponse translated = null;
        ApiException lastError = null;
        for (ModelInfo visionModel : visionCandidates) {
            try {
                translated = providerAdapter.chat(visionModel, request);
                break;
            } catch (ApiException exception) {
                if (isNonRetryableVisionError(exception)) {
                    throw exception;
                }
                lastError = exception;
                modelRegistry.updateHealth(visionModel.getId(), 0.0D);
            }
        }
        if (translated == null) {
            throw lastError == null ? ApiException.unavailable("无可用低档视觉翻译模型") : lastError;
        }

        String description = extractContent(translated);
        recordUsage(apiKey, translated.getModel(), translated);
        request.setMessages(VisionTranslator.translateImages(request.getMessages(), description));
        request.setModality("text");
        request.setModel("auto");

        String sessionId = resolveSessionId(request, user, apiKey);
        request.setSessionId(sessionId);
        AutoCloseable upstreamSlot = upstreamRequestGate.acquire();
        List<ModelInfo> highCandidates = modelRegistry.listByPool("text").stream()
                .filter(ModelInfo::isEnabled)
                .filter(item -> item.getHealthScore() != null && item.getHealthScore() >= 0)
                .toList();
        RelayStreamListener listener = new RelayStreamListener(apiKey, sessionId, upstreamSlot);
        SseEmitter emitter;
        try {
            emitter = streamSwitchOrchestrator.execute(request, highCandidates, sessionId, "text", true,
                    streamTimeoutMillis, listener);
        } catch (RuntimeException exception) {
            listener.closeUpstreamSlot();
            throw exception;
        }
        RelayStream stream = new RelayStream(emitter, listener);
        stream.attach();
        return emitter;
    }

    private ChatResponse handleVisionTranslatedRequest(ChatRequest request, ApiKeyEntity apiKey, UserEntity user) {
        log.info("vision-translate path, messages={}", request.getMessages().size());
        List<ModelInfo> visionCandidates = chooseVisionTranslatorCandidates(apiKey.getId(), request.getMessages());
        ChatResponse translated = null;
        ApiException lastError = null;
        for (ModelInfo visionModel : visionCandidates) {
            try {
                translated = providerAdapter.chat(visionModel, request);
                break;
            } catch (ApiException exception) {
                if (isNonRetryableVisionError(exception)) {
                    throw exception;
                }
                lastError = exception;
                modelRegistry.updateHealth(visionModel.getId(), 0.0D);
            }
        }
        if (translated == null) {
            throw lastError == null ? ApiException.unavailable("无可用低档视觉翻译模型") : lastError;
        }

        String description = extractContent(translated);
        recordUsage(apiKey, translated.getModel(), translated);
        request.setMessages(VisionTranslator.translateImages(request.getMessages(), description));
        request.setModality("text");
        request.setModel("auto");

        ChatResponse response = executeNonStreamWithFallback(request, apiKey, user, "text", true);
        response.getXRelay().setModelPool("text");
        response.getXRelay().setSwitched(true);
        response.getXRelay().setTranslated(true);
        return response;
    }

    private List<ModelInfo> chooseVisionTranslatorCandidates(String apiKeyId, List<Message> messages) {
        int tokenEstimate = estimateTokens(messages);
        List<ModelInfo> visionModels = modelRegistry.listByPool("vision").stream()
                .filter(model -> ModelTier.LOW == model.getTier())
                .filter(model -> model.getHealthScore() == null || model.getHealthScore() >= 0)
                .toList();
        if (visionModels.isEmpty()) {
            visionModels = modelRegistry.listByPool("vision").stream()
                    .filter(ModelInfo::isEnabled)
                    .filter(item -> item.getHealthScore() == null || item.getHealthScore() >= 0)
                    .toList();
        }
        List<ModelInfo> quotaEligible = visionModels.stream()
                .filter(model -> quotaLedger.hasQuota(apiKeyId, model.getId(), tokenEstimate))
                .toList();
        return quotaEligible.isEmpty() ? visionModels : quotaEligible;
    }

    private boolean isNonRetryableVisionError(ApiException exception) {
        return exception.getStatus().is4xxClientError()
                && exception.getStatus().value() != 404 && exception.getStatus().value() != 429;
    }

    private String extractContent(ChatResponse response) {
        if (response.getChoices() != null && !response.getChoices().isEmpty()
                && response.getChoices().get(0).getMessage() != null) {
            String content = response.getChoices().get(0).getMessage().getContent();
            if (content != null && !content.isBlank()) {
                return content;
            }
        }
        return "[图像内容描述缺失]";
    }

    private void recordUsage(ApiKeyEntity apiKey, String modelId, ChatResponse response) {
        if (response.getUsage() != null) {
            quotaLedger.record(apiKey.getId(), modelId, response.getUsage().getTotalTokens());
            response.getXRelay().setQuotaUsed(quotaLedger.used(apiKey.getId(), modelId));
            response.getXRelay().setQuotaLimit(quotaLedger.limit(apiKey.getId(), modelId));
        }
        metrics.recordChat(response.getModel(), true);
    }

    private int parsePriority(Integer priority) {
        return priority == null ? 0 : Math.max(0, priority);
    }

    private double parseWeight(Double weight) {
        return weight == null ? 1.0D : Math.max(0.1D, weight);
    }

    private int estimateTokens(List<Message> messages) {
        return messages.stream()
                .mapToInt(message -> (message.getContent() == null ? 0 : message.getContent().length()) / 4 + 8)
                .sum();
    }

    private String resolveSessionId(ChatRequest request, UserEntity user, ApiKeyEntity apiKey) {
        if (request.getSessionId() != null && !request.getSessionId().isBlank()) {
            String existing = sessionStore.find(request.getSessionId())
                    .filter(session -> session.getUserId().equals(user.getId()))
                    .map(Session::getId)
                    .orElse(null);
            if (existing != null) {
                return existing;
            }
            Session created = sessionStore.create(user.getId(), apiKey.getId());
            created.setId(request.getSessionId());
            sessionStore.save(created);
            return request.getSessionId();
        }
        return sessionStore.create(user.getId(), apiKey.getId()).getId();
    }

    private ApiKeyEntity authenticatedApiKey(HttpServletRequest request) {
        Object key = request.getAttribute("relay.apiKey");
        if (key instanceof ApiKeyEntity entity) {
            return entity;
        }
        throw ApiException.unauthorized("缺少 API Key");
    }

    private UserEntity authenticatedUser(HttpServletRequest request) {
        Object user = request.getAttribute("relay.user");
        if (user instanceof UserEntity entity) {
            return entity;
        }
        throw ApiException.unauthorized("未认证用户");
    }

    private void closeSlot(AutoCloseable upstreamSlot) {
        try {
            upstreamSlot.close();
        } catch (Exception ignored) {
        }
    }

    private boolean hasHighTierVisionModel() {
        return modelRegistry.listByPool("vision").stream()
                .anyMatch(model -> ModelTier.HIGH == model.getTier());
    }

    private final class RelayStream {
        private final SseEmitter emitter;
        private final RelayStreamListener listener;
        private final AtomicBoolean closed = new AtomicBoolean();

        private RelayStream(SseEmitter emitter, RelayStreamListener listener) {
            this.emitter = emitter;
            this.listener = listener;
        }

        private void attach() {
            emitter.onCompletion(this::finish);
            emitter.onTimeout(this::finish);
            emitter.onError(error -> finish());
        }

        private void finish() {
            if (closed.compareAndSet(false, true)) {
                listener.closeUpstreamSlot();
            }
        }
    }

    private final class RelayStreamListener implements StreamModelSwitchOrchestrator.RelayStreamListener {
        private final ApiKeyEntity apiKey;
        private final String sessionId;
        private final AutoCloseable upstreamSlot;
        private final AtomicBoolean closed = new AtomicBoolean();

        private RelayStreamListener(ApiKeyEntity apiKey, String sessionId, AutoCloseable upstreamSlot) {
            this.apiKey = apiKey;
            this.sessionId = sessionId;
            this.upstreamSlot = upstreamSlot;
        }

        @Override
        public StreamModelSwitchOrchestrator.QuotaSnapshot recordUsage(String modelId, StreamChunk.Usage usage) {
            if (modelId == null || usage == null || usage.getTotalTokens() == null || usage.getTotalTokens() <= 0) {
                return null;
            }
            quotaLedger.record(apiKey.getId(), modelId, usage.getTotalTokens());
            return new StreamModelSwitchOrchestrator.QuotaSnapshot(
                    quotaLedger.used(apiKey.getId(), modelId),
                    quotaLedger.limit(apiKey.getId(), modelId));
        }

        @Override
        public void finish(String sessionId, String modelId, StreamChunk.Usage usage, String content) {
            try {
                if (modelId == null) {
                    return;
                }
                metrics.recordChat(modelId, true);
                String targetSessionId = sessionId != null ? sessionId : this.sessionId;
                if (targetSessionId != null && sessionStore.find(targetSessionId).isPresent()) {
                    String assistantContent = content != null && !content.isBlank()
                            ? content
                            : (usage != null ? "[流式完成]" : "[流式无内容]");
                    sessionStore.append(targetSessionId, Message.builder()
                            .role("assistant")
                            .content(assistantContent)
                            .build(), modelId);
                }
            } finally {
                closeUpstreamSlot();
            }
        }

        @Override
        public void closeUpstreamSlot() {
            if (closed.compareAndSet(false, true) && upstreamSlot != null) {
                closeSlot(upstreamSlot);
            }
        }
    }
}
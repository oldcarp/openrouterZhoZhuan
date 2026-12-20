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
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.model.VisionTranslator;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.router.ModelRouter;
import com.openrouter.relay.scheduler.ModelScheduler;
import com.openrouter.relay.scheduler.UpstreamRequestGate;
import com.openrouter.relay.scheduler.fallback.ModelSwitchOrchestrator;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator.UpstreamEventListener;
import com.openrouter.relay.session.SessionConversationManager;
import com.openrouter.relay.session.SessionConversationManager.SessionTurn;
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

import java.util.ArrayList;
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
    private final SessionConversationManager sessionConversationManager;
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
        this.sessionConversationManager = new SessionConversationManager(sessionStore);
        this.quotaLedger = quotaLedger;
        this.metrics = metrics;
        this.switchOrchestrator = switchOrchestrator;
        this.streamSwitchOrchestrator = streamSwitchOrchestrator;
        this.upstreamRequestGate = upstreamRequestGate;
    }

    private UpstreamEventListener upstreamEventListener(SseEmitter emitter,
                                                         RelayStreamListener relayListener) {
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
        SessionTurn turn = sessionConversationManager.begin(request, user.getId(), apiKey.getId());
        if (Boolean.TRUE.equals(request.getStream())) {
            httpResponse.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
            httpResponse.setCharacterEncoding("UTF-8");
            try {
                return handleStream(request, apiKey, user, turn);
            } catch (RuntimeException exception) {
                turn.close();
                throw exception;
            }
        }
        try {
            return handleNonStream(request, apiKey, user, turn);
        } finally {
            turn.close();
        }
    }

    private ChatResponse handleNonStream(ChatRequest request, ApiKeyEntity apiKey,
                                         UserEntity user, SessionTurn turn) {
        String requested = request.getModel();
        if (requested != null && !requested.isBlank() && !"auto".equalsIgnoreCase(requested)) {
            ModelInfo routed = modelRouter.route(request);
            trimForModel(request, routed.getContextLength());
            ChatResponse response;
            AutoCloseable upstreamSlot = upstreamRequestGate.acquire();
            try {
                response = providerAdapter.chat(routed, request);
                response.getXRelay().setSessionId(turn.sessionId());
                response.getXRelay().setModelPool(routed.getModality());
                response.getXRelay().setSwitched(false);
            } finally {
                closeSlot(upstreamSlot);
            }
            completeTurn(turn, response);
            recordUsage(apiKey, actualModelId(response), response);
            return response;
        }

        String modality = modalityDetector.detect(request.getMessages(), request.getModality());
        request.setModality(modality);
        ChatResponse response;
        if ("vision".equals(modality) && !hasHighTierVisionModel()
                && VisionTranslator.needsTranslation(request.getMessages())) {
            response = handleVisionTranslatedRequest(request, apiKey, user);
        } else {
            response = executeNonStreamWithFallback(request, apiKey, user, modality, false);
        }
        response.getXRelay().setSessionId(turn.sessionId());
        response.getXRelay().setModelPool(modality);
        completeTurn(turn, response);
        recordUsage(apiKey, actualModelId(response), response);
        return response;
    }

    private ChatResponse executeNonStreamWithFallback(ChatRequest request, ApiKeyEntity apiKey, UserEntity user,
                                                      String modality, boolean translated) {
        List<Message> preview = contextTrimmer.trim(request.getMessages(), maxPoolContext(modality),
                sessionMaxMessages, recentMessages);
        int tokenEstimate = estimateTokens(preview);
        ModelInfo model = modelScheduler.choose(modality, apiKey.getId(), tokenEstimate,
                parsePriority(request.getPriority()), parseWeight(request.getWeight()));
        List<ModelInfo> candidates = orderedCandidates(modality, model);

        ChatResponse response;
        AutoCloseable upstreamSlot = upstreamRequestGate.acquire();
        try {
            response = switchOrchestrator.execute(request, candidates, request.getSessionId());
        } finally {
            closeSlot(upstreamSlot);
        }
        if (translated) {
            response.getXRelay().setTranslated(true);
        }
        return response;
    }

    private SseEmitter handleStream(ChatRequest request, ApiKeyEntity apiKey,
                                    UserEntity user, SessionTurn turn) {
        if (request.getModel() != null && !request.getModel().isBlank()
                && !"auto".equalsIgnoreCase(request.getModel())) {
            return handleRequestedModelStream(request, apiKey, user, turn);
        }

        String modality = modalityDetector.detect(request.getMessages(), request.getModality());
        request.setModality(modality);
        if ("vision".equals(modality) && !hasHighTierVisionModel()
                && VisionTranslator.needsTranslation(request.getMessages())) {
            return handleVisionStream(request, apiKey, user, turn);
        }

        List<Message> preview = contextTrimmer.trim(request.getMessages(), maxPoolContext(modality),
                sessionMaxMessages, recentMessages);
        int tokenEstimate = estimateTokens(preview);
        ModelInfo scheduled = modelScheduler.choose(modality, apiKey.getId(), tokenEstimate,
                parsePriority(request.getPriority()), parseWeight(request.getWeight()));
        List<ModelInfo> candidates = orderedCandidates(modality, scheduled);

        AutoCloseable upstreamSlot = upstreamRequestGate.acquire();
        RelayStreamListener listener = new RelayStreamListener(apiKey, turn, upstreamSlot);
        SseEmitter emitter;
        try {
            turn.persistUserMessages(scheduled.getId());
            emitter = streamSwitchOrchestrator.execute(request, candidates, turn.sessionId(), modality, false,
                    streamTimeoutMillis, listener);
        } catch (RuntimeException exception) {
            listener.closeUpstreamSlot();
            throw exception;
        }
        RelayStream stream = new RelayStream(emitter, listener);
        stream.attach();
        return emitter;
    }

    private SseEmitter handleRequestedModelStream(ChatRequest request, ApiKeyEntity apiKey,
                                                   UserEntity user, SessionTurn turn) {
        ModelInfo routed = modelRouter.route(request);
        trimForModel(request, routed.getContextLength());

        AutoCloseable upstreamSlot = upstreamRequestGate.acquire();
        RelayStreamListener listener = new RelayStreamListener(apiKey, turn, upstreamSlot);
        SseEmitter emitter = new SseEmitter(streamTimeoutMillis);
        UpstreamEventListener upstreamListener = upstreamEventListener(emitter, listener);
        upstreamListener.configure(turn.sessionId(), routed.getModality(), routed.getId(), false, false);
        try {
            turn.persistUserMessages(routed.getId());
            providerAdapter.stream(routed, request, upstreamListener);
        } catch (Exception exception) {
            listener.closeUpstreamSlot();
            log.warn("requested stream failed, model={}", routed.getId(), exception);
            throw exception instanceof ApiException apiException
                    ? apiException
                    : ApiException.upstream("上游流式请求失败");
        }
        RelayStream stream = new RelayStream(emitter, listener);
        stream.attach();
        return emitter;
    }

    private SseEmitter handleVisionStream(ChatRequest request, ApiKeyEntity apiKey,
                                          UserEntity user, SessionTurn turn) {
        log.info("vision-translate stream path, messages={}", request.getMessages().size());
        List<ModelInfo> visionCandidates = chooseVisionTranslatorCandidates(apiKey.getId(), request.getMessages());
        ChatResponse translated = translateVision(request, visionCandidates);
        String description = extractContent(translated);
        recordUsage(apiKey, translated.getModel(), translated);
        request.setMessages(VisionTranslator.translateImages(request.getMessages(), description));
        request.setModality("text");
        request.setModel("auto");

        List<ModelInfo> highCandidates = modelRegistry.listByPool("text").stream()
                .filter(ModelInfo::isEnabled)
                .filter(item -> item.getHealthScore() != null && item.getHealthScore() >= 0)
                .toList();
        String initialModel = highCandidates.isEmpty() ? "" : highCandidates.get(0).getId();

        AutoCloseable upstreamSlot = upstreamRequestGate.acquire();
        RelayStreamListener listener = new RelayStreamListener(apiKey, turn, upstreamSlot);
        SseEmitter emitter;
        try {
            turn.persistUserMessages(initialModel);
            emitter = streamSwitchOrchestrator.execute(request, highCandidates, turn.sessionId(), "text", true,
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
        ChatResponse translated = translateVision(request, visionCandidates);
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

    private ChatResponse translateVision(ChatRequest request, List<ModelInfo> visionCandidates) {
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
        return translated;
    }

    private List<ModelInfo> orderedCandidates(String modality, ModelInfo preferred) {
        List<ModelInfo> candidates = new ArrayList<>();
        if (preferred != null && preferred.isEnabled()) {
            candidates.add(preferred);
        }
        modelRegistry.listByPool(modality).stream()
                .filter(ModelInfo::isEnabled)
                .filter(item -> item.getHealthScore() != null && item.getHealthScore() >= 0)
                .filter(item -> preferred == null || !Objects.equals(item.getId(), preferred.getId()))
                .forEach(candidates::add);
        return candidates;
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

    private void completeTurn(SessionTurn turn, ChatResponse response) {
        turn.complete(actualModelId(response), assistantMessage(response));
    }

    private String actualModelId(ChatResponse response) {
        if (response.getXRelay() != null && response.getXRelay().getModelUsed() != null
                && !response.getXRelay().getModelUsed().isBlank()) {
            return response.getXRelay().getModelUsed();
        }
        return response.getModel();
    }

    private Message assistantMessage(ChatResponse response) {
        if (response.getChoices() != null && !response.getChoices().isEmpty()
                && response.getChoices().get(0).getMessage() != null) {
            Message source = response.getChoices().get(0).getMessage();
            Message.MessageBuilder builder = Message.builder()
                    .role(source.getRole() == null || source.getRole().isBlank() ? "assistant" : source.getRole())
                    .content(source.getContent())
                    .name(source.getName())
                    .toolCallId(source.getToolCallId());
            if (source.getContentParts() != null) {
                builder.contentParts(new ArrayList<>(source.getContentParts()));
            }
            if (source.getToolCalls() != null) {
                builder.toolCalls(new ArrayList<>(source.getToolCalls()));
            }
            Message message = builder.build();
            if (message.getContent() == null
                    && (message.getContentParts() == null || message.getContentParts().isEmpty())
                    && (message.getToolCalls() == null || message.getToolCalls().isEmpty())) {
                message.setContent("[无正文]");
            }
            return message;
        }
        return Message.builder().role("assistant").content("[无正文]").build();
    }

    private void recordUsage(ApiKeyEntity apiKey, String modelId, ChatResponse response) {
        if (response.getUsage() != null) {
            quotaLedger.record(apiKey.getId(), modelId, response.getUsage().getTotalTokens());
            response.getXRelay().setQuotaUsed(quotaLedger.used(apiKey.getId(), modelId));
            response.getXRelay().setQuotaLimit(quotaLedger.limit(apiKey.getId(), modelId));
        }
        metrics.recordChat(response.getModel(), true);
    }

    private void trimForModel(ChatRequest request, Long contextLength) {
        request.setMessages(contextTrimmer.trim(request.getMessages(), contextLength,
                sessionMaxMessages, recentMessages));
    }

    private Long maxPoolContext(String modality) {
        return modelRegistry.listByPool(modality).stream()
                .map(ModelInfo::getContextLength)
                .filter(Objects::nonNull)
                .max(Long::compare)
                .orElse(null);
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
        private final SessionTurn turn;
        private final AutoCloseable upstreamSlot;
        private final AtomicBoolean closed = new AtomicBoolean();

        private RelayStreamListener(ApiKeyEntity apiKey, SessionTurn turn, AutoCloseable upstreamSlot) {
            this.apiKey = apiKey;
            this.turn = turn;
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
                String assistantContent = content != null && !content.isBlank()
                        ? content
                        : (usage != null ? "[流式完成]" : "[流式无内容]");
                turn.complete(modelId, Message.builder()
                        .role("assistant")
                        .content(assistantContent)
                        .build());
            } finally {
                closeUpstreamSlot();
            }
        }

        @Override
        public void closeUpstreamSlot() {
            if (closed.compareAndSet(false, true) && upstreamSlot != null) {
                closeSlot(upstreamSlot);
            }
            turn.close();
        }
    }
}

package com.openrouter.relay.api.controller;

import com.openrouter.relay.adapter.ProviderAdapter;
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
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.router.ModelRouter;
import com.openrouter.relay.scheduler.ModelScheduler;
import com.openrouter.relay.scheduler.fallback.ModelSwitchOrchestrator;
import com.openrouter.relay.session.SessionStore;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Objects;

@RestController
@RequestMapping("/v1/chat")
@RequiredArgsConstructor
public class ChatController {

    private final ModelRouter modelRouter;
    private final ModelScheduler modelScheduler;
    private final ModelRegistry modelRegistry;
    private final ProviderAdapter providerAdapter;
    private final SessionStore sessionStore;
    private final QuotaLedger quotaLedger;
    private final RelayMetrics metrics;
    private final ModelSwitchOrchestrator switchOrchestrator;
    private final ModalityDetector modalityDetector = new ModalityDetector();
    private final ContextTrimmer contextTrimmer = new ContextTrimmer();

    @Value("${relay.session.max-messages:40}")
    private int sessionMaxMessages;

    @Value("${relay.context.recent-messages:10}")
    private int recentMessages;

    @PostMapping("/completions")
    public ChatResponse completions(@RequestBody ChatRequest request, HttpServletRequest httpRequest) {
        ApiKeyEntity apiKey = authenticatedApiKey(httpRequest);
        UserEntity user = authenticatedUser(httpRequest);
        if (request.getMessages() == null || request.getMessages().isEmpty()) {
            throw ApiException.badRequest("messages 不能为空");
        }
        String requested = request.getModel();
        if (requested != null && !requested.isBlank() && !"auto".equalsIgnoreCase(requested)) {
            ChatResponse response = providerAdapter.chat(modelRouter.route(request), request);
            response.getXRelay().setSessionId(resolveSessionId(request, user, apiKey));
            response.getXRelay().setModelPool(modelRegistry.find(requested).map(ModelInfo::getModality).orElse("text"));
            response.getXRelay().setSwitched(false);
            recordUsage(apiKey, requested, response);
            return response;
        }

        String modality = modalityDetector.detect(request.getMessages(), request.getModality());
        request.setModality(modality);
        Long context = modelRegistry.listByPool(modality).stream()
                .map(ModelInfo::getContextLength)
                .filter(Objects::nonNull)
                .max(Long::compare)
                .orElse(null);
        List<Message> trimmed = contextTrimmer.trim(request.getMessages(), context, sessionMaxMessages, recentMessages);
        request.setMessages(trimmed);

        int tokenEstimate = estimateTokens(trimmed);
        ModelInfo model = modelScheduler.choose(modality, apiKey.getId(), tokenEstimate);
        List<ModelInfo> candidates = modelRegistry.listByPool(modality).stream()
                .filter(ModelInfo::isEnabled)
                .filter(item -> item.getHealthScore() != null && item.getHealthScore() >= 0)
                .toList();
        String sessionId = resolveSessionId(request, user, apiKey);
        request.setSessionId(sessionId);
        if (!trimmed.isEmpty()) {
            sessionStore.append(sessionId, trimmed.get(trimmed.size() - 1), model.getId());
        }

        ChatResponse response = switchOrchestrator.execute(request, candidates, sessionId);
        response.getXRelay().setSessionId(sessionId);
        response.getXRelay().setModelPool(modality);
        recordUsage(apiKey, response.getModel(), response);
        return response;
    }

    private void recordUsage(ApiKeyEntity apiKey, String modelId, ChatResponse response) {
        if (response.getUsage() != null) {
            quotaLedger.record(apiKey.getId(), modelId, response.getUsage().getTotalTokens());
            response.getXRelay().setQuotaUsed(quotaLedger.used(apiKey.getId(), modelId));
            response.getXRelay().setQuotaLimit(quotaLedger.limit(apiKey.getId(), modelId));
        }
        metrics.recordChat(response.getModel(), true);
    }

    private int estimateTokens(List<Message> messages) {
        return messages.stream()
                .mapToInt(message -> (message.getContent() == null ? 0 : message.getContent().length()) / 4 + 8)
                .sum();
    }

    private String resolveSessionId(ChatRequest request, UserEntity user, ApiKeyEntity apiKey) {
        if (request.getSessionId() != null && !request.getSessionId().isBlank()) {
            return request.getSessionId();
        }
        return sessionStore.create(user.getId(), apiKey.getId()).getId();
    }

    private ApiKeyEntity authenticatedApiKey(HttpServletRequest request) {
        Object key = request.getAttribute("relay.apiKey");
        if (key instanceof ApiKeyEntity entity) {
            return entity;
        }
        throw ApiException.unauthorized("未认证 API Key");
    }

    private UserEntity authenticatedUser(HttpServletRequest request) {
        Object user = request.getAttribute("relay.user");
        if (user instanceof UserEntity entity) {
            return entity;
        }
        throw ApiException.unauthorized("未认证用户");
    }
}

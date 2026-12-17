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

import java.util.ArrayList;
import java.util.List;

@RequiredArgsConstructor
public class ModelSwitchOrchestrator {

    private static final int MAX_ATTEMPTS = 5;

    private final ProviderAdapter providerAdapter;
    private final ModelRegistry modelRegistry;
    private final RelayMetrics metrics;
    private final SwitchRecorder switchRecorder;

    public ChatResponse execute(ChatRequest request, List<ModelInfo> fallbacks, String sessionId) {
        List<ModelInfo> attempts = new ArrayList<>();
        for (ModelInfo model : fallbacks) {
            if (attempts.size() >= MAX_ATTEMPTS || !model.isEnabled()) {
                continue;
            }
            attempts.add(model);
            try {
                ChatResponse response = providerAdapter.chat(model, request);
                if (!Boolean.TRUE.equals(response.getXRelay().getSwitched())) {
                    response.getXRelay().setSwitched(attempts.size() > 1);
                }
                if (attempts.size() > 1) {
                    metrics.recordSwitch(attempts.get(0).getId(), model.getId());
                    switchRecorder.record(sessionId, attempts.get(0).getId(), model.getId(), "upstream_failure");
                }
                return response;
            } catch (ApiException exception) {
                if (isNonRetryable(exception)) {
                    throw exception;
                }
                modelRegistry.updateHealth(model.getId(), 0.0D);
            }
        }
        throw ApiException.unavailable("全部候选免费模型均不可用，请稍后重试");
    }

    private boolean isNonRetryable(ApiException exception) {
        return exception.getStatus().is4xxClientError()
                && !exception.getStatus().isSameCodeAs(HttpStatus.TOO_MANY_REQUESTS);
    }
}

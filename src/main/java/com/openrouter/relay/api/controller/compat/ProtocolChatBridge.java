package com.openrouter.relay.api.controller.compat;

import com.openrouter.relay.api.controller.ChatController;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.Choice;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.ToolCall;
import com.openrouter.relay.model.Usage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class ProtocolChatBridge {

    private final ChatController chatController;
    private final ModelRegistry modelRegistry;
    private final RelayProperties properties;

    public ChatResponse complete(ChatRequest request, HttpServletRequest httpRequest,
                                 HttpServletResponse httpResponse) {
        request.setModel(resolveModel(request.getModel()));
        request.setStream(false);
        Object result = chatController.completions(request, httpRequest, httpResponse);
        if (result instanceof ChatResponse response) {
            return response;
        }
        throw ApiException.unavailable("兼容协议未能获得聊天响应");
    }

    public String resolveModel(String requested) {
        if (requested == null || requested.isBlank() || "auto".equalsIgnoreCase(requested)) {
            return "auto";
        }
        String normalized = requested.trim();
        if (normalized.startsWith("models/")) {
            normalized = normalized.substring("models/".length());
        }
        if (modelRegistry.find(normalized)
                .filter(model -> model.isEnabled() && Boolean.TRUE.equals(model.getChinaAvailable()))
                .isPresent()) {
            return normalized;
        }
        return properties.getCompat().isAutoRouteUnknownModels() ? "auto" : normalized;
    }

    public String text(ChatResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return "";
        }
        Message message = response.getChoices().get(0).getMessage();
        return message == null || message.getContent() == null ? "" : message.getContent();
    }

    public List<ToolCall> toolCalls(ChatResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return List.of();
        }
        Message message = response.getChoices().get(0).getMessage();
        return message == null || message.getToolCalls() == null ? List.of() : message.getToolCalls();
    }

    public Usage usage(ChatResponse response) {
        return response == null || response.getUsage() == null ? new Usage(0, 0, 0) : response.getUsage();
    }

    public String responseModel(ChatResponse response, String fallback) {
        if (response != null && response.getXRelay() != null
                && response.getXRelay().getModelUsed() != null) {
            return response.getXRelay().getModelUsed();
        }
        if (response != null && response.getModel() != null) {
            return response.getModel();
        }
        return fallback == null || fallback.isBlank() ? "auto" : fallback;
    }

    public String finishReason(ChatResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return "stop";
        }
        Choice choice = response.getChoices().get(0);
        return choice.getFinishReason() == null ? "stop" : choice.getFinishReason();
    }
}
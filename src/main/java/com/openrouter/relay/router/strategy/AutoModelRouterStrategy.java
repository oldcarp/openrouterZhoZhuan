package com.openrouter.relay.router.strategy;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ModelInfo;

import java.util.Comparator;
import java.util.List;

public class AutoModelRouterStrategy implements RouterStrategy {

    @Override
    public ModelInfo select(ChatRequest request, List<ModelInfo> candidates) {
        String modality = normalizeModality(request.getModality());
        boolean needsReasoning = needsReasoning(request);
        boolean needsTools = needsTools(request);
        List<ModelInfo> pool = candidates.stream()
                .filter(model -> modality.equalsIgnoreCase(model.getModality()))
                .filter(model -> Boolean.TRUE.equals(model.getChinaAvailable()) || "text".equals(modality))
                .filter(model -> Boolean.TRUE.equals(model.getReasoning()) || !needsReasoning)
                .filter(model -> Boolean.TRUE.equals(model.getTools()) || !needsTools)
                .filter(model -> model.getHealthScore() == null || model.getHealthScore() >= 0)
                .sorted(Comparator.comparingInt((ModelInfo model) -> parsePriority(model.getPriority()))
                        .thenComparingDouble((ModelInfo model) -> model.getHealthScore() == null ? 0D : -model.getHealthScore()))
                .toList();
        return pool.stream().findFirst()
                .orElseThrow(() -> ApiException.unavailable("暂无符合请求能力的可用免费模型"));
    }

    private String normalizeModality(String modality) {
        return "vision".equalsIgnoreCase(modality) ? "vision" : "text";
    }

    private boolean needsReasoning(ChatRequest request) {
        return request.getMetadata() != null && Boolean.TRUE.equals(request.getMetadata().get("reasoning"));
    }

    private boolean needsTools(ChatRequest request) {
        return request.getTools() != null && !request.getTools().isEmpty();
    }

    private int parsePriority(String priority) {
        try {
            return Integer.parseInt(priority == null ? "99" : priority);
        } catch (NumberFormatException exception) {
            return 99;
        }
    }
}

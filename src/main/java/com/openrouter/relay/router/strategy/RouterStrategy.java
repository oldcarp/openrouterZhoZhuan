package com.openrouter.relay.router.strategy;

import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ModelInfo;

import java.util.List;

public interface RouterStrategy {
    ModelInfo select(ChatRequest request, List<ModelInfo> candidates);
}

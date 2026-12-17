package com.openrouter.relay.adapter;

import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ModelInfo;

import java.util.List;

public interface ProviderAdapter {

    ChatResponse chat(ModelInfo model, ChatRequest request);

    List<ModelInfo> listModels();

    boolean probe(ModelInfo model);
}

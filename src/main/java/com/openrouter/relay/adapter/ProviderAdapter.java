package com.openrouter.relay.adapter;

import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ModelInfo;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;

public interface ProviderAdapter {

    ChatResponse chat(ModelInfo model, ChatRequest request);

    SseEmitter stream(ModelInfo model, ChatRequest request, StreamModelSwitchOrchestrator.UpstreamEventListener listener) throws IOException;

    List<ModelInfo> listModels();

    boolean probe(ModelInfo model);
}

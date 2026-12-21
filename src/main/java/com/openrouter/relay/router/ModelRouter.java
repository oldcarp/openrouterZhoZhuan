package com.openrouter.relay.router;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.router.strategy.RouterStrategy;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class ModelRouter {

    private final RouterStrategy routerStrategy;
    private final ModelRegistry modelRegistry;

    public ModelInfo route(ChatRequest request) {
        String requested = request.getModel();
        if (requested != null && !requested.isBlank() && !"auto".equalsIgnoreCase(requested)) {
            return modelRegistry.find(requested)
                    .filter(model -> model.isEnabled() && Boolean.TRUE.equals(model.getChinaAvailable()))
                    .orElseThrow(() -> ApiException.notFound("指定模型不存在或未启用"));
        }
        return routerStrategy.select(request, modelRegistry.listEnabled());
    }
}

package com.openrouter.relay.refresh;

import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class ModelHealthProbeScheduler {

    private final ModelRegistry modelRegistry;
    private final ProviderAdapter providerAdapter;

    @Scheduled(fixedDelayString = "${relay.health.probe-interval-millis:300000}",
            initialDelayString = "${relay.health.probe-initial-delay-millis:60000}")
    public void probe() {
        List<ModelInfo> models = modelRegistry.listEnabled();
        for (ModelInfo model : models) {
            boolean healthy = providerAdapter.probe(model);
            modelRegistry.updateHealth(model.getId(), healthy ? 100.0D : 0.0D);
            if (!healthy) {
                log.warn("模型健康探测失败: {}", model.getId());
            }
        }
    }
}

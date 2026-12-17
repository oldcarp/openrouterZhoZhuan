package com.openrouter.relay.api.controller;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/models")
@RequiredArgsConstructor
public class ModelController {

    private final ModelRegistry modelRegistry;

    @GetMapping
    public List<ModelInfo> list() {
        return modelRegistry.listEnabled();
    }

    @GetMapping("/status")
    public List<Map<String, Object>> status() {
        return modelRegistry.listEnabled().stream().map(model -> {
            Map<String, Object> status = new LinkedHashMap<>();
            status.put("model_id", model.getId());
            status.put("modality", model.getModality());
            status.put("enabled", model.isEnabled());
            status.put("health_score", model.getHealthScore());
            status.put("china_available", model.getChinaAvailable());
            status.put("reasoning", model.getReasoning());
            status.put("tools", model.getTools());
            status.put("context_length", model.getContextLength());
            status.put("priority", model.getPriority());
            status.put("tier", model.getTier() == null ? null : model.getTier().name());
            status.put("updated_at", model.getUpdatedAt());
            return status;
        }).toList();
    }
}

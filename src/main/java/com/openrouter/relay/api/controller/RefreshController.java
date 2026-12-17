package com.openrouter.relay.api.controller;

import com.openrouter.relay.refresh.ModelSnapshotRefresher;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/v1/models")
@RequiredArgsConstructor
public class RefreshController {

    private final ModelSnapshotRefresher refresher;

    @PostMapping("/refresh")
    public Map<String, Object> refresh() {
        var snapshot = refresher.refresh();
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("fetched_date", snapshot.fetchedDate().toString());
        response.put("fetched_at", snapshot.fetchedAt().toString());
        response.put("model_count", snapshot.models().size());
        response.put("models", snapshot.models().stream().map(model -> model.getId()).toList());
        return response;
    }
}

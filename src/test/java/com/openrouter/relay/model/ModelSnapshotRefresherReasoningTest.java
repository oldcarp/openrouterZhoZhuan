package com.openrouter.relay.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.refresh.ModelSnapshotRefresher;
import com.openrouter.relay.refresh.ModelSnapshotStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModelSnapshotRefresherReasoningTest {

    @TempDir
    Path tempDir;

    @Test
    void recognizesBothReasoningParameterNames() {
        ObjectMapper mapper = new ObjectMapper();
        var root = mapper.createObjectNode();
        var model = mapper.createObjectNode();
        model.put("id", "nvidia/nemotron-3.5-lightning:free");
        model.put("name", "Nemotron Lightning");
        model.put("context_length", 1_000_000);
        model.putArray("architecture").addObject().putArray("input_modalities").add("text");
        model.putArray("supported_parameters").add("reasoning").add("tools");
        root.putArray("data").add(model);

        ModelRepository repository = mock(ModelRepository.class);
        when(repository.count()).thenReturn(0L);
        when(repository.findByEnabledTrueOrderByPriorityAsc()).thenReturn(java.util.List.of());
        when(repository.save(any(EntityModel.class))).thenAnswer(invocation -> invocation.getArgument(0));
        doNothing().when(repository).deleteAll();

        ModelRegistry registry = new ModelRegistry(repository);
        var refresher = new ModelSnapshotRefresher(
                new okhttp3.OkHttpClient(), mapper, registry,
                new ModelSnapshotStore(tempDir.resolve("snapshot.json")),
                "https://invalid.invalid/api/v1", "invalid", false);

        var snapshot = refresher.refresh();
        ModelInfo parsed = snapshot.models().get(0);

        assertThat(parsed.getReasoning()).isTrue();
        assertThat(parsed.getTools()).isTrue();
    }
}
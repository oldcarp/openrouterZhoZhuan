package com.openrouter.relay.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.refresh.ModelSnapshotRefresher;
import com.openrouter.relay.refresh.ModelSnapshotStore;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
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
    void parsesOpenRouterPromptAndCompletionPricing() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var root = mapper.createObjectNode();
        var model = mapper.createObjectNode();
        model.put("id", "z-ai/cost-model:free");
        model.put("name", "Cost Model");
        model.put("context_length", 32_000);
        var architecture = model.putObject("architecture");
        architecture.putArray("input_modalities").add("text");
        model.putArray("supported_parameters").add("tools");
        var pricing = model.putObject("pricing");
        pricing.put("prompt", "0.000001");
        pricing.put("completion", "0.000002");
        var unavailable = mapper.createObjectNode();
        unavailable.put("id", "vendor/unavailable:free");
        unavailable.put("name", "Unavailable Model");
        unavailable.put("context_length", 32_000);
        unavailable.putObject("architecture").putArray("input_modalities").add("text");
        unavailable.putArray("supported_parameters").add("tools");
        root.putArray("data").add(model).add(unavailable);
        String body = mapper.writeValueAsString(root);
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(chain -> new Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ResponseBody.create(body, MediaType.get("application/json")))
                        .build())
                .build();

        ModelRepository repository = mock(ModelRepository.class);
        when(repository.count()).thenReturn(0L);
        when(repository.findByEnabledTrueOrderByPriorityAsc()).thenReturn(java.util.List.of());
        when(repository.save(any(EntityModel.class))).thenAnswer(invocation -> invocation.getArgument(0));
        doNothing().when(repository).deleteAll();
        ModelRegistry registry = new ModelRegistry(repository);
        var refresher = new ModelSnapshotRefresher(client, mapper, registry,
                new ModelSnapshotStore(tempDir.resolve("cost-snapshot.json")),
                "https://example.test/api/v1", "test-key", true);

        var refreshed = refresher.refresh();
        ModelInfo parsed = refreshed.models().get(0);

        assertThat(refreshed.models()).extracting(ModelInfo::getId)
                .containsExactly("z-ai/cost-model:free");
        assertThat(parsed.getInputCost()).isEqualTo(0.000001D);
        assertThat(parsed.getOutputCost()).isEqualTo(0.000002D);
    }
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
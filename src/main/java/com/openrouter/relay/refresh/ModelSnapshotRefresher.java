package com.openrouter.relay.refresh;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.coordination.DistributedJobGuard;
import com.openrouter.relay.coordination.LeaseLockManager;
import com.openrouter.relay.error.UpstreamError;
import com.openrouter.relay.error.UpstreamErrorClassifier;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.DefaultModelCatalog;
import com.openrouter.relay.model.ModelCategory;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.ModelSnapshot;
import com.openrouter.relay.model.TierAssigner;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Value;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.StreamSupport;

@Slf4j
public class ModelSnapshotRefresher {

    private static final Set<String> BLOCKED_IDS = Set.of(
            "meta/muse-ember-1.1:free",
            "liquid/lfm-3-1.7b:free",
            "scaledown/toolcall-fast:free");

    private final OkHttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ModelRegistry modelRegistry;
    private final ModelSnapshotStore snapshotStore;
    private final UpstreamErrorClassifier errorClassifier = new UpstreamErrorClassifier();
    private final String baseUrl;
    private final String apiKey;
    private final boolean enabled;
    private final DistributedJobGuard jobGuard;

    public ModelSnapshotRefresher(OkHttpClient httpClient,
                                  ObjectMapper objectMapper,
                                  ModelRegistry modelRegistry,
                                  ModelSnapshotStore snapshotStore,
                                  @Value("${relay.upstream.base-url:https://openrouter.ai/api/v1}") String baseUrl,
                                  @Value("${relay.upstream.api-key:}") String apiKey,
                                  @Value("${relay.refresh.enabled:true}") boolean enabled) {
        this(httpClient, objectMapper, modelRegistry, snapshotStore, baseUrl, apiKey, enabled, null);
    }

    public ModelSnapshotRefresher(OkHttpClient httpClient,
                                  ObjectMapper objectMapper,
                                  ModelRegistry modelRegistry,
                                  ModelSnapshotStore snapshotStore,
                                  String baseUrl,
                                  String apiKey,
                                  boolean enabled,
                                  DistributedJobGuard jobGuard) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.modelRegistry = modelRegistry;
        this.snapshotStore = snapshotStore;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.enabled = enabled;
        this.jobGuard = jobGuard;
    }

    public ModelSnapshot refresh() {
        if (jobGuard == null) {
            return doRefresh();
        }
        LeaseLockManager.Lease lease = jobGuard.tryAcquire("model-refresh")
                .orElseThrow(() -> ApiException.conflict("模型刷新任务正在执行"));
        try (lease) {
            return doRefresh();
        }
    }

    private ModelSnapshot doRefresh() {
        List<ModelInfo> models = fetchRemoteSafely();
        applyTier(models);
        LocalDateTime now = LocalDateTime.now();
        ModelSnapshot snapshot = new ModelSnapshot(LocalDate.now(), now, models);
        snapshotStore.save(snapshot);
        modelRegistry.replaceAll(models);
        log.info("模型快照已刷新，启用模型数={}", models.size());
        return snapshot;
    }

    public ModelSnapshot currentSnapshot() {
        return snapshotStore.current().orElseGet(() -> {
            List<ModelInfo> models = availableDefaultModels();
            ModelSnapshot snapshot = new ModelSnapshot(LocalDate.now(), LocalDateTime.now(), models);
            snapshotStore.save(snapshot);
            return snapshot;
        });
    }

    private List<ModelInfo> fetchRemoteSafely() {
        if (!enabled || apiKey == null || apiKey.isBlank()) {
            return availableDefaultModels();
        }
        Request request = new Request.Builder()
                .url(baseUrl + "/models")
                .get()
                .header("Authorization", "Bearer " + apiKey)
                .build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                String body = response.body() == null ? "" : response.body().string();
                UpstreamError error = errorClassifier.classify(response.code(), body);
                log.warn("OpenRouter 模型拉取失败，使用本地快照: {}", error.getMessage());
                return availableDefaultModels();
            }
            JsonNode root = objectMapper.readTree(response.body() == null ? "{}" : response.body().string());
            List<ModelInfo> models = new ArrayList<>();
            StreamSupport.stream(root.path("data").spliterator(), false)
                    .filter(node -> node.path("id").asText().contains(":free"))
                    .map(this::toModelInfo)
                    .filter(model -> !BLOCKED_IDS.contains(model.getId()))
                    .filter(model -> Boolean.TRUE.equals(model.getChinaAvailable()))
                    .forEach(models::add);
            return models;
        } catch (IOException exception) {
            log.warn("OpenRouter 模型拉取异常，使用本地快照: {}", exception.getMessage());
            return availableDefaultModels();
        }
    }

    /**
     * 首次刷新前也不能把中国区域不可用模型暴露为启用候选。
     */
    private List<ModelInfo> availableDefaultModels() {
        return DefaultModelCatalog.models().stream()
                .filter(model -> Boolean.TRUE.equals(model.getChinaAvailable()))
                .toList();
    }

    /**
     * 以 DeepSeek 为性能基准，对当日收集到的免费模型进行档位划分。
     */
    private void applyTier(List<ModelInfo> models) {
        List<ModelInfo> deepseekBenchmarks = models.stream()
                .filter(model -> model.getId() != null && model.getId().toLowerCase().contains("deepseek"))
                .toList();
        for (ModelInfo model : models) {
            model.setTier(TierAssigner.assign(model, deepseekBenchmarks));
        }
    }

    private ModelInfo toModelInfo(JsonNode node) {
        String id = node.path("id").asText();
        JsonNode architecture = node.path("architecture");
        JsonNode pricing = node.path("pricing");
        List<String> modalities = readStringArray(architecture.path("input_modalities"));
        List<String> parameters = readStringArray(node.path("supported_parameters"));
        String modality = modalities.contains("text") && modalities.stream().anyMatch(item -> !item.equals("text"))
                ? "vision"
                : "text";
        boolean reasoning = parameters.contains("reasoning") || parameters.contains("reasoning_effort");
        boolean tools = parameters.contains("tools") || parameters.contains("tool_choice");
        int priority = id.contains("glm") ? 0 : id.contains("nemotron") ? 1 : 9;
        return ModelInfo.builder()
                .id(id)
                .name(node.path("name").asText(id))
                .contextLength(node.path("context_length").asLong(0L))
                .inputCost(pricing.path("prompt").asDouble(0.0D))
                .outputCost(pricing.path("completion").asDouble(0.0D))
                .reasoning(reasoning)
                .tools(tools)
                .modality(modality)
                .category(modality.equals("vision") ? ModelCategory.VISION_PRIMARY.getCode() : ModelCategory.TEXT_PRIMARY.getCode())
                .description("OpenRouter 实时快照")
                .inputModalities(modalities)
                .supportedParameters(parameters)
                .enabled(true)
                .priority(String.valueOf(priority))
                .healthScore(100.0D)
                .chinaAvailable(id.startsWith("z-ai") || id.startsWith("~z-ai"))
                .updatedAt(LocalDateTime.now())
                .build();
    }

    private List<String> readStringArray(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node.isArray()) {
            node.forEach(item -> values.add(item.asText()));
        }
        return values;
    }
}
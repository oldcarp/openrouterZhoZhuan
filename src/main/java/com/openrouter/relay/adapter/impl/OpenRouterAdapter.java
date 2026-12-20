package com.openrouter.relay.adapter.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.error.UpstreamError;
import com.openrouter.relay.error.UpstreamErrorClassifier;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.Choice;
import com.openrouter.relay.model.ContentPart;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ToolCall;
import com.openrouter.relay.model.Usage;
import com.openrouter.relay.model.XRelay;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator;
import jakarta.annotation.PreDestroy;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class OpenRouterAdapter implements ProviderAdapter {

    private static final Logger log = LoggerFactory.getLogger(OpenRouterAdapter.class);
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    private final OkHttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final RelayProperties.Upstream upstream;
    private final UpstreamErrorClassifier errorClassifier = new UpstreamErrorClassifier();
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "relay-upstream-stream");
        thread.setDaemon(true);
        return thread;
    });

    public OpenRouterAdapter(OkHttpClient httpClient, ObjectMapper objectMapper, RelayProperties.Upstream upstream) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.upstream = upstream;
    }

    @Override
    public ChatResponse chat(ModelInfo model, ChatRequest request) {
        ObjectNode body = createChatBody(model, request);
        body.put("stream", false);
        try (Response response = httpClient.newCall(buildChatRequest(body).build()).execute()) {
            String responseBody = response.body() == null ? "" : response.body().string();
            if (!response.isSuccessful()) {
                throw toApiException(response, responseBody);
            }
            JsonNode root = objectMapper.readTree(responseBody);
            ChatResponse.ChatResponseBuilder builder = ChatResponse.builder()
                    .id("cmpl-" + UUID.randomUUID())
                    .object("chat.completion")
                    .model(model.getId())
                    .usage(root.hasNonNull("usage") ? toUsage(root.path("usage")) : null);
            JsonNode choices = root.path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                JsonNode choice = choices.get(0);
                builder.choices(List.of(Choice.builder()
                        .index(choice.path("index").asInt(0))
                        .message(toMessage(choice.path("message")))
                        .finishReason(choice.path("finish_reason").asText("stop"))
                        .build()));
            } else {
                builder.choices(List.of(Choice.builder()
                        .index(0)
                        .message(Message.builder().role("assistant").build())
                        .finishReason("stop")
                        .build()));
            }
            builder.xRelay(XRelay.builder()
                    .sessionId(request.getSessionId())
                    .modelPool(model.getModality())
                    .modelUsed(model.getId())
                    .upstreamModel(root.path("model").asText(model.getId()))
                    .switched(false)
                    .build());
            return builder.build();
        } catch (IOException exception) {
            throw ApiException.upstream("上游 OpenRouter 请求失败: " + exception.getMessage());
        }
    }

    @Override
    public SseEmitter stream(ModelInfo model, ChatRequest request,
                             StreamModelSwitchOrchestrator.UpstreamEventListener listener) throws IOException {
        ObjectNode body = createChatBody(model, request);
        body.put("stream", true);
        Response response = null;
        try {
            response = httpClient.newCall(buildChatRequest(body).build()).execute();
            if (!response.isSuccessful()) {
                String upstreamBody = response.body() == null ? "" : response.body().string();
                log.warn("upstream stream rejected, status={}, body={}", response.code(), upstreamBody);
                throw toApiException(response, upstreamBody);
            }
            if (response.body() == null) {
                throw ApiException.upstream("上游未返回流式响应体");
            }
            BufferedSource source = response.body().source();
            String firstData = readFirstData(source);
            if (firstData == null) {
                throw ApiException.upstream("上游未返回有效流式数据");
            }
            listener.onRawData(firstData);
            Response ongoing = response;
            response = null;
            executor.execute(() -> pumpRemaining(source, ongoing, listener));
            return listener.emitter();
        } catch (ApiException exception) {
            closeQuietly(response);
            throw exception;
        } catch (IOException exception) {
            closeQuietly(response);
            log.warn("upstream stream failed before first data", exception);
            throw ApiException.upstream("上游流式读取失败: " + exception.getMessage());
        }
    }

    private String readFirstData(BufferedSource source) throws IOException {
        String line;
        while ((line = source.readUtf8Line()) != null) {
            if (line.isEmpty() || line.startsWith(":")) {
                continue;
            }
            if (!line.startsWith("data:")) {
                continue;
            }
            String data = line.substring(5).trim();
            if (data.isEmpty()) {
                continue;
            }
            if ("[DONE]".equals(data)) {
                throw ApiException.upstream("上游未返回有效流式数据");
            }
            return data;
        }
        return null;
    }

    private void pumpRemaining(BufferedSource source, Response response,
                               StreamModelSwitchOrchestrator.UpstreamEventListener listener) {
        try {
            String line;
            while ((line = source.readUtf8Line()) != null) {
                if (line.isEmpty()) {
                    continue;
                }
                if (line.startsWith(":")) {
                    listener.onComment(line.substring(1).trim());
                    continue;
                }
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5).trim();
                if (data.isEmpty()) {
                    continue;
                }
                if ("[DONE]".equals(data)) {
                    listener.complete();
                    return;
                }
                listener.onRawData(data);
            }
            listener.complete();
        } catch (IOException exception) {
            log.warn("upstream stream read failed, status={}", response.code(), exception);
            listener.fail(exception);
        } finally {
            closeQuietly(response);
        }
    }

    @Override
    public List<ModelInfo> listModels() {
        Request request = new Request.Builder()
                .url(upstream.getBaseUrl() + "/models")
                .get()
                .header("Authorization", "Bearer " + upstream.getApiKey())
                .build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw toApiException(response, response.body() == null ? "" : response.body().string());
            }
            JsonNode root = objectMapper.readTree(response.body() == null ? "{}" : response.body().string());
            return java.util.stream.StreamSupport.stream(root.path("data").spliterator(), false)
                    .filter(node -> node.path("id").asText().contains(":free"))
                    .map(this::toModelInfo)
                    .toList();
        } catch (IOException exception) {
            throw ApiException.upstream("获取 OpenRouter 模型列表失败");
        }
    }

    @Override
    public boolean probe(ModelInfo model) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", model.getId());
        body.set("messages", objectMapper.createArrayNode().add(objectMapper.createObjectNode()
                .put("role", "user")
                .put("content", "ping")));
        body.put("max_tokens", 1);
        try (Response response = httpClient.newCall(buildChatRequest(body).build()).execute()) {
            return response.isSuccessful();
        } catch (IOException exception) {
            return false;
        }
    }

    private ObjectNode createChatBody(ModelInfo model, ChatRequest request) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", model.getId());
        body.set("messages", serializeMessages(request.getMessages()));
        if (request.getMaxTokens() != null) {
            body.put("max_tokens", request.getMaxTokens());
        }
        if (request.getTemperature() != null) {
            body.put("temperature", request.getTemperature());
        }
        if (request.getTools() != null && !request.getTools().isEmpty()) {
            body.set("tools", objectMapper.valueToTree(request.getTools()));
        }
        return body;
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    private void closeQuietly(Response response) {
        if (response == null) {
            return;
        }
        try {
            response.close();
        } catch (Exception ignored) {
            // 上游响应关闭失败不影响中转结果。
        }
    }

    private Request.Builder buildChatRequest(ObjectNode body) {
        return new Request.Builder()
                .url(upstream.getBaseUrl() + "/chat/completions")
                .post(RequestBody.create(body.toString(), JSON))
                .header("Authorization", "Bearer " + upstream.getApiKey())
                .header("HTTP-Referer", "openrouter-relay")
                .header("X-Title", "OpenRouter Relay");
    }

    private ApiException toApiException(Response response, String body) {
        UpstreamError error = errorClassifier.classify(response.code(), body);
        error.setRetryAfterMillis(parseRetryAfter(response.header("Retry-After")));
        return errorClassifier.toApiException(error);
    }

    private Usage toUsage(JsonNode usage) {
        return Usage.builder()
                .promptTokens(usage.path("prompt_tokens").asInt())
                .completionTokens(usage.path("completion_tokens").asInt())
                .totalTokens(usage.path("total_tokens").asInt())
                .build();
    }

    private long parseRetryAfter(String retryAfter) {
        if (retryAfter == null || retryAfter.isBlank()) {
            return 0L;
        }
        try {
            long seconds = Long.parseLong(retryAfter.trim());
            return Math.max(0L, seconds) * 1000L;
        } catch (NumberFormatException exception) {
            return 0L;
        }
    }

    private ArrayNode serializeMessages(List<Message> messages) {
        ArrayNode array = objectMapper.createArrayNode();
        if (messages == null) {
            return array;
        }
        for (Message message : messages) {
            ObjectNode node = objectMapper.createObjectNode();
            node.put("role", message.getRole());
            serializeContent(node, message);
            if (message.getToolCalls() != null && !message.getToolCalls().isEmpty()) {
                node.set("tool_calls", objectMapper.valueToTree(message.getToolCalls()));
            }
            if (message.getToolCallId() != null) {
                node.put("tool_call_id", message.getToolCallId());
            }
            array.add(node);
        }
        return array;
    }

    private void serializeContent(ObjectNode node, Message message) {
        if (message.getContent() != null) {
            node.put("content", message.getContent());
            return;
        }
        if (message.getContentParts() == null || message.getContentParts().isEmpty()) {
            node.putNull("content");
            return;
        }
        ArrayNode content = objectMapper.createArrayNode();
        for (ContentPart part : message.getContentParts()) {
            ObjectNode partNode = objectMapper.createObjectNode();
            if (part.getType() != null) {
                partNode.put("type", part.getType());
            }
            if (part.getText() != null) {
                partNode.put("text", part.getText());
            }
            if (part.getImageUrl() != null) {
                partNode.set("image_url", objectMapper.valueToTree(part.getImageUrl()));
            }
            if (part.getAudioUrl() != null) {
                partNode.set("audio_url", objectMapper.valueToTree(part.getAudioUrl()));
            }
            if (part.getVideoUrl() != null) {
                partNode.set("video_url", objectMapper.valueToTree(part.getVideoUrl()));
            }
            content.add(partNode);
        }
        node.set("content", content);
    }

    private Message toMessage(JsonNode node) {
        Message message = Message.builder().role(node.path("role").asText("assistant")).build();
        JsonNode content = node.path("content");
        if (content.isTextual()) {
            message.setContent(content.asText());
        }
        if (node.has("tool_calls")) {
            message.setToolCalls(objectMapper.convertValue(node.path("tool_calls"),
                    objectMapper.getTypeFactory().constructCollectionType(List.class, ToolCall.class)));
        }
        return message;
    }

    private ModelInfo toModelInfo(JsonNode node) {
        return com.openrouter.relay.model.DefaultModelCatalog.models().stream()
                .filter(model -> model.getId().equals(node.path("id").asText()))
                .findFirst()
                .orElseGet(() -> com.openrouter.relay.model.ModelInfo.builder()
                        .id(node.path("id").asText())
                        .name(node.path("name").asText(node.path("id").asText()))
                        .modality("text")
                        .inputCost(0.0D)
                        .outputCost(0.0D)
                        .enabled(true)
                        .priority("9")
                        .healthScore(100.0D)
                        .reasoning(false)
                        .tools(false)
                        .chinaAvailable(false)
                        .description("OpenRouter 自动获取")
                        .build());
    }
}
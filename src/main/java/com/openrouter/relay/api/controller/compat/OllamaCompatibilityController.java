package com.openrouter.relay.api.controller.compat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ContentPart;
import com.openrouter.relay.model.ImageUrl;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.ToolCall;
import com.openrouter.relay.model.Usage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class OllamaCompatibilityController {

    private static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson");

    private final ProtocolChatBridge bridge;
    private final ModelRegistry modelRegistry;
    private final ObjectMapper objectMapper;

    @GetMapping("/tags")
    public Map<String, Object> tags() {
        List<Map<String, Object>> models = new ArrayList<>();
        for (ModelInfo model : modelRegistry.listEnabled()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", model.getId());
            item.put("model", model.getId());
            item.put("modified_at", modifiedAt(model.getUpdatedAt()));
            item.put("size", 0);
            item.put("digest", "sha256:" + digest(model.getId()));
            item.put("details", Map.of(
                    "parent_model", "",
                    "format", "remote",
                    "family", model.getModality() == null ? "text" : model.getModality(),
                    "families", List.of(model.getModality() == null ? "text" : model.getModality()),
                    "parameter_size", "free",
                    "quantization_level", "remote"));
            models.add(item);
        }
        return Map.of("models", models);
    }

    @GetMapping("/version")
    public Map<String, Object> version() {
        return Map.of("version", "openrouter-relay-compatible");
    }

    @GetMapping("/ps")
    public Map<String, Object> running() {
        return Map.of("models", List.of());
    }

    @PostMapping("/show")
    public ResponseEntity<?> show(@RequestBody JsonNode body) {
        String name = body.path("model").asText(body.path("name").asText(""));
        return modelRegistry.find(name).map(this::showObject)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(404).body(Map.of("error", "model not found")));
    }

    @PostMapping("/chat")
    public ResponseEntity<?> chat(@RequestBody JsonNode body,
                                  HttpServletRequest request,
                                  HttpServletResponse response) {
        try {
            String model = textOr(body.path("model"), "auto");
            boolean stream = body.path("stream").asBoolean(true);
            ChatRequest chatRequest = ChatRequest.builder()
                    .model(model)
                    .messages(ollamaMessages(body.path("messages")))
                    .sessionId(textOr(body.path("session_id"), ""))
                    .maxTokens(intOrNull(body.path("options").path("num_predict")))
                    .temperature(doubleOrNull(body.path("options").path("temperature")))
                    .stream(false)
                    .build();
            ChatResponse chatResponse = bridge.complete(chatRequest, request, response);
            if (stream) {
                String lineOne = json(chatChunk(chatResponse, model, false, true));
                String lineTwo = json(chatChunk(chatResponse, model, true, false));
                return ResponseEntity.ok().contentType(NDJSON)
                        .body(lineOne + "\n" + lineTwo + "\n");
            }
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(chatChunk(chatResponse, model, true, true));
        } catch (ApiException exception) {
            return ResponseEntity.status(exception.getStatus())
                    .body(Map.of("error", exception.getMessage()));
        }
    }

    @PostMapping("/generate")
    public ResponseEntity<?> generate(@RequestBody JsonNode body,
                                      HttpServletRequest request,
                                      HttpServletResponse response) {
        try {
            String model = textOr(body.path("model"), "auto");
            boolean stream = body.path("stream").asBoolean(true);
            List<Message> messages = new ArrayList<>();
            String system = textOr(body.path("system"), "");
            if (!system.isBlank()) {
                messages.add(Message.builder().role("system").content(system).build());
            }
            messages.add(Message.builder().role("user")
                    .content(textOr(body.path("prompt"), "")).build());
            ChatRequest chatRequest = ChatRequest.builder()
                    .model(model)
                    .messages(messages)
                    .sessionId(textOr(body.path("session_id"), ""))
                    .maxTokens(intOrNull(body.path("options").path("num_predict")))
                    .temperature(doubleOrNull(body.path("options").path("temperature")))
                    .stream(false)
                    .build();
            ChatResponse chatResponse = bridge.complete(chatRequest, request, response);
            if (stream) {
                String first = json(generateChunk(chatResponse, model, false, true));
                String last = json(generateChunk(chatResponse, model, true, false));
                return ResponseEntity.ok().contentType(NDJSON)
                        .body(first + "\n" + last + "\n");
            }
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(generateChunk(chatResponse, model, true, true));
        } catch (ApiException exception) {
            return ResponseEntity.status(exception.getStatus())
                    .body(Map.of("error", exception.getMessage()));
        }
    }

    private List<Message> ollamaMessages(JsonNode messages) {
        List<Message> result = new ArrayList<>();
        if (messages != null && messages.isArray()) {
            for (JsonNode item : messages) {
                String role = item.path("role").asText("user");
                if ("tool".equalsIgnoreCase(role)) {
                    role = "tool";
                } else if ("assistant".equalsIgnoreCase(role)) {
                    role = "assistant";
                } else if ("system".equalsIgnoreCase(role)) {
                    role = "system";
                } else {
                    role = "user";
                }
                List<ContentPart> parts = new ArrayList<>();
                JsonNode images = item.path("images");
                if (images.isArray()) {
                    for (JsonNode image : images) {
                        String value = image.asText("");
                        if (!value.isBlank()) {
                            String url = value.startsWith("data:") || value.startsWith("http")
                                    ? value : "data:image/png;base64," + value;
                            parts.add(ContentPart.builder().type("image_url")
                                    .imageUrl(ImageUrl.builder().url(url).build()).build());
                        }
                    }
                }
                Message.MessageBuilder builder = Message.builder().role(role)
                        .content(item.path("content").asText(""));
                if (!parts.isEmpty()) {
                    builder.contentParts(parts);
                }
                if (item.path("tool_calls").isArray()) {
                    List<ToolCall> calls = new ArrayList<>();
                    for (JsonNode call : item.path("tool_calls")) {
                        JsonNode function = call.path("function");
                        calls.add(ToolCall.builder()
                                .id(call.path("id").asText("call_" + calls.size()))
                                .type("function")
                                .function(com.openrouter.relay.model.FunctionCall.builder()
                                        .name(function.path("name").asText(""))
                                        .arguments(json(function.path("arguments"))).build())
                                .build());
                    }
                    if (!calls.isEmpty()) {
                        builder.toolCalls(calls);
                    }
                }
                result.add(builder.build());
            }
        }
        if (result.isEmpty()) {
            result.add(Message.builder().role("user").content("").build());
        }
        return result;
    }

    private Map<String, Object> chatChunk(ChatResponse response, String requestedModel,
                                           boolean done, boolean includeContent) {
        String model = bridge.responseModel(response, requestedModel);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", includeContent ? bridge.text(response) : "");
        List<ToolCall> calls = bridge.toolCalls(response);
        if (done && !calls.isEmpty()) {
            List<Map<String, Object>> toolCalls = new ArrayList<>();
            for (ToolCall call : calls) {
                Map<String, Object> function = new LinkedHashMap<>();
                function.put("name", call.getFunction() == null ? "" : call.getFunction().getName());
                function.put("arguments", jsonObject(call.getFunction() == null
                        ? "{}" : call.getFunction().getArguments()));
                toolCalls.add(Map.of("function", function));
            }
            message.put("tool_calls", toolCalls);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("model", model);
        result.put("created_at", Instant.now().toString());
        result.put("message", message);
        result.put("done", done);
        if (done) {
            Usage usage = bridge.usage(response);
            result.put("done_reason", bridge.finishReason(response));
            result.put("total_duration", 0);
            result.put("load_duration", 0);
            result.put("prompt_eval_count", intValue(usage.getPromptTokens()));
            result.put("eval_count", intValue(usage.getCompletionTokens()));
        }
        return result;
    }

    private Map<String, Object> generateChunk(ChatResponse response, String requestedModel,
                                               boolean done, boolean includeContent) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("model", bridge.responseModel(response, requestedModel));
        result.put("created_at", Instant.now().toString());
        result.put("response", includeContent ? bridge.text(response) : "");
        result.put("done", done);
        if (done) {
            Usage usage = bridge.usage(response);
            result.put("done_reason", bridge.finishReason(response));
            result.put("context", List.of());
            result.put("total_duration", 0);
            result.put("load_duration", 0);
            result.put("prompt_eval_count", intValue(usage.getPromptTokens()));
            result.put("eval_count", intValue(usage.getCompletionTokens()));
        }
        return result;
    }

    private Map<String, Object> showObject(ModelInfo model) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("modelfile", "# Managed by OpenRouter Relay: " + model.getId());
        result.put("parameters", "temperature 0.7");
        result.put("template", "{{ .Prompt }}");
        result.put("details", Map.of(
                "parent_model", "",
                "format", "remote",
                "family", model.getModality() == null ? "text" : model.getModality(),
                "families", List.of(model.getModality() == null ? "text" : model.getModality()),
                "parameter_size", "free",
                "quantization_level", "remote"));
        result.put("model_info", Map.of(
                "general.architecture", model.getModality() == null ? "text" : model.getModality(),
                "general.basename", model.getId()));
        return result;
    }

    private Object jsonObject(String value) {
        try {
            JsonNode node = objectMapper.readTree(value == null || value.isBlank() ? "{}" : value);
            return node != null && node.isObject() ? node : Map.of();
        } catch (Exception exception) {
            return Map.of();
        }
    }

    private String modifiedAt(LocalDateTime value) {
        LocalDateTime resolved = value == null ? LocalDateTime.now() : value;
        return resolved.toInstant(ZoneOffset.UTC).toString();
    }

    private String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            return "unknown";
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            return "{}";
        }
    }

    private String textOr(JsonNode node, String fallback) {
        return node != null && node.isTextual() && !node.asText().isBlank() ? node.asText() : fallback;
    }

    private Integer intOrNull(JsonNode node) {
        return node != null && node.isNumber() ? node.asInt() : null;
    }

    private Double doubleOrNull(JsonNode node) {
        return node != null && node.isNumber() ? node.asDouble() : null;
    }

    private int intValue(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }
}
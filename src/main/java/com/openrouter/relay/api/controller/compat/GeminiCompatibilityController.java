package com.openrouter.relay.api.controller.compat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ContentPart;
import com.openrouter.relay.model.Function;
import com.openrouter.relay.model.FunctionCall;
import com.openrouter.relay.model.ImageUrl;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.Tool;
import com.openrouter.relay.model.ToolCall;
import com.openrouter.relay.model.Usage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/v1beta")
@RequiredArgsConstructor
public class GeminiCompatibilityController {

    private static final MediaType EVENT_STREAM = MediaType.TEXT_EVENT_STREAM;

    private final ProtocolChatBridge bridge;
    private final ModelRegistry modelRegistry;
    private final ObjectMapper objectMapper;

    @GetMapping("/models")
    public Map<String, Object> models() {
        List<Map<String, Object>> models = new ArrayList<>();
        for (ModelInfo model : modelRegistry.listEnabled()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", "models/" + model.getId());
            item.put("displayName", model.getName() == null ? model.getId() : model.getName());
            item.put("description", model.getDescription() == null ? "" : model.getDescription());
            item.put("inputTokenLimit", model.getContextLength() == null ? 0 : model.getContextLength());
            item.put("outputTokenLimit", 8192);
            item.put("supportedGenerationMethods", List.of("generateContent", "streamGenerateContent"));
            models.add(item);
        }
        return Map.of("models", models);
    }

    @PostMapping("/models/{model}:generateContent")
    public ResponseEntity<?> generateContent(@PathVariable String model,
                                             @RequestBody JsonNode body,
                                             HttpServletRequest request,
                                             HttpServletResponse response) {
        try {
            ChatRequest chatRequest = chatRequest(model, body);
            ChatResponse chatResponse = bridge.complete(chatRequest, request, response);
            return ResponseEntity.ok(geminiObject(chatResponse, model));
        } catch (ApiException exception) {
            return error(exception);
        }
    }

    @PostMapping("/models/{model}:streamGenerateContent")
    public ResponseEntity<?> streamGenerateContent(@PathVariable String model,
                                                   @RequestBody JsonNode body,
                                                   @RequestParam(required = false) String alt,
                                                   HttpServletRequest request,
                                                   HttpServletResponse response) {
        try {
            ChatRequest chatRequest = chatRequest(model, body);
            ChatResponse chatResponse = bridge.complete(chatRequest, request, response);
            Map<String, Object> payload = geminiObject(chatResponse, model);
            if ("sse".equalsIgnoreCase(alt)) {
                return ResponseEntity.ok().contentType(EVENT_STREAM)
                        .body("data: " + json(payload) + "\n\n");
            }
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body("[" + json(payload) + "]");
        } catch (ApiException exception) {
            return error(exception);
        }
    }

    private ChatRequest chatRequest(String pathModel, JsonNode body) {
        List<Message> messages = new ArrayList<>();
        JsonNode system = body.has("systemInstruction")
                ? body.path("systemInstruction") : body.path("system_instruction");
        String systemText = geminiText(system.path("parts"));
        if (systemText.isBlank() && system.isTextual()) {
            systemText = system.asText();
        }
        if (!systemText.isBlank()) {
            messages.add(Message.builder().role("system").content(systemText).build());
        }
        JsonNode contents = body.path("contents");
        if (contents.isArray()) {
            for (JsonNode content : contents) {
                appendContent(messages, content);
            }
        }
        if (messages.isEmpty()) {
            messages.add(Message.builder().role("user").content("").build());
        }
        JsonNode config = body.has("generationConfig")
                ? body.path("generationConfig") : body.path("generation_config");
        return ChatRequest.builder()
                .model("models/" + pathModel)
                .messages(messages)
                .sessionId(textOr(body.path("session_id"), ""))
                .maxTokens(intOrNull(config.path("maxOutputTokens"),
                        intOrNull(config.path("max_output_tokens"), null)))
                .temperature(doubleOrNull(config.path("temperature")))
                .tools(geminiTools(body.path("tools")))
                .stream(false)
                .build();
    }

    private void appendContent(List<Message> messages, JsonNode content) {
        String role = content.path("role").asText("user");
        role = "model".equalsIgnoreCase(role) || "assistant".equalsIgnoreCase(role)
                ? "assistant" : "user";
        StringBuilder text = new StringBuilder();
        List<ContentPart> parts = new ArrayList<>();
        List<ToolCall> calls = new ArrayList<>();
        List<Message> toolResponses = new ArrayList<>();
        JsonNode sourceParts = content.path("parts");
        if (sourceParts.isArray()) {
            for (JsonNode part : sourceParts) {
                if (part.path("text").isTextual()) {
                    appendText(text, part.path("text").asText());
                }
                JsonNode inline = part.has("inlineData") ? part.path("inlineData") : part.path("inline_data");
                if (inline.isObject()) {
                    String mime = inline.path("mimeType").asText(
                            inline.path("mime_type").asText("image/png"));
                    String data = inline.path("data").asText("");
                    if (!data.isBlank()) {
                        parts.add(ContentPart.builder().type("image_url")
                                .imageUrl(ImageUrl.builder()
                                        .url("data:" + mime + ";base64," + data).build()).build());
                    }
                }
                JsonNode functionCall = part.has("functionCall")
                        ? part.path("functionCall") : part.path("function_call");
                if (functionCall.isObject()) {
                    calls.add(ToolCall.builder()
                            .id("call_" + UUID.randomUUID().toString().replace("-", ""))
                            .type("function")
                            .function(FunctionCall.builder()
                                    .name(functionCall.path("name").asText(""))
                                    .arguments(json(functionCall.path("args").isMissingNode()
                                            ? Map.of() : functionCall.path("args")))
                                    .build())
                            .build());
                }
                JsonNode functionResponse = part.has("functionResponse")
                        ? part.path("functionResponse") : part.path("function_response");
                if (functionResponse.isObject()) {
                    toolResponses.add(Message.builder().role("tool")
                            .toolCallId(functionResponse.path("id").asText(
                                    functionResponse.path("name").asText("")))
                            .content(json(functionResponse.path("response"))).build());
                }
            }
        }
        String combined = text.toString();
        if (!combined.isBlank() || !parts.isEmpty() || (role.equals("assistant") && !calls.isEmpty())) {
            Message.MessageBuilder builder = Message.builder().role(role).content(combined);
            if (!parts.isEmpty()) {
                builder.contentParts(parts);
            }
            if (!calls.isEmpty()) {
                builder.toolCalls(calls);
            }
            messages.add(builder.build());
        }
        messages.addAll(toolResponses);
    }

    private List<Tool> geminiTools(JsonNode tools) {
        if (!tools.isArray() || tools.isEmpty()) {
            return null;
        }
        List<Tool> result = new ArrayList<>();
        for (JsonNode wrapper : tools) {
            JsonNode declarations = wrapper.has("functionDeclarations")
                    ? wrapper.path("functionDeclarations") : wrapper.path("function_declarations");
            if (!declarations.isArray()) {
                continue;
            }
            for (JsonNode declaration : declarations) {
                String name = declaration.path("name").asText("");
                if (name.isBlank()) {
                    continue;
                }
                JsonNode schema = declaration.has("parameters")
                        ? declaration.path("parameters") : declaration.path("parametersJsonSchema");
                result.add(Tool.builder().type("function")
                        .function(Function.builder()
                                .name(name)
                                .description(declaration.path("description").asText(""))
                                .parameters(parameters(schema))
                                .build())
                        .build());
            }
        }
        return result.isEmpty() ? null : result;
    }

    private Map<String, Object> geminiObject(ChatResponse response, String requestedModel) {
        String model = bridge.responseModel(response, requestedModel);
        List<Map<String, Object>> parts = new ArrayList<>();
        String text = bridge.text(response);
        if (!text.isBlank()) {
            parts.add(Map.of("text", text));
        }
        List<ToolCall> calls = bridge.toolCalls(response);
        for (ToolCall call : calls) {
            Map<String, Object> functionCall = new LinkedHashMap<>();
            functionCall.put("name", call.getFunction() == null ? "" : call.getFunction().getName());
            functionCall.put("args", jsonObject(call.getFunction() == null ? "{}" : call.getFunction().getArguments()));
            parts.add(Map.of("functionCall", functionCall));
        }
        if (parts.isEmpty()) {
            parts.add(Map.of("text", ""));
        }
        Usage usage = bridge.usage(response);
        Map<String, Object> candidate = new LinkedHashMap<>();
        candidate.put("content", Map.of("role", "model", "parts", parts));
        candidate.put("finishReason", geminiFinishReason(bridge.finishReason(response), !calls.isEmpty()));
        candidate.put("index", 0);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("candidates", List.of(candidate));
        result.put("usageMetadata", Map.of(
                "promptTokenCount", intValue(usage.getPromptTokens()),
                "candidatesTokenCount", intValue(usage.getCompletionTokens()),
                "totalTokenCount", intValue(usage.getTotalTokens())));
        result.put("modelVersion", model);
        result.put("x_relay", response == null ? Map.of() : response.getXRelay());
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

    private String geminiFinishReason(String finishReason, boolean hasTools) {
        if (hasTools) {
            return "STOP";
        }
        if ("length".equalsIgnoreCase(finishReason)) {
            return "MAX_TOKENS";
        }
        return "STOP";
    }

    private String geminiText(JsonNode parts) {
        if (!parts.isArray()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        parts.forEach(part -> {
            if (part.path("text").isTextual()) {
                appendText(builder, part.path("text").asText());
            }
        });
        return builder.toString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parameters(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Map.of("type", "object", "properties", Map.of());
        }
        try {
            return objectMapper.convertValue(node, Map.class);
        } catch (RuntimeException exception) {
            return Map.of("type", "object", "properties", Map.of());
        }
    }

    private ResponseEntity<Map<String, Object>> error(ApiException exception) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", exception.getStatus().value());
        error.put("message", exception.getMessage());
        error.put("status", exception.getStatus().name());
        return ResponseEntity.status(exception.getStatus()).body(Map.of("error", error));
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            return "{}";
        }
    }

    private void appendText(StringBuilder builder, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (builder.length() > 0) {
            builder.append('\n');
        }
        builder.append(text);
    }

    private String textOr(JsonNode node, String fallback) {
        return node != null && node.isTextual() && !node.asText().isBlank() ? node.asText() : fallback;
    }

    private Integer intOrNull(JsonNode node, Integer fallback) {
        return node != null && node.isNumber() ? Integer.valueOf(node.asInt()) : fallback;
    }

    private Double doubleOrNull(JsonNode node) {
        return node != null && node.isNumber() ? node.asDouble() : null;
    }

    private int intValue(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }
}
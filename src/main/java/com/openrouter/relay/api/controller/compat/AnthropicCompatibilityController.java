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
import com.openrouter.relay.model.Tool;
import com.openrouter.relay.model.ToolCall;
import com.openrouter.relay.model.Usage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class AnthropicCompatibilityController {

    private static final MediaType EVENT_STREAM = MediaType.TEXT_EVENT_STREAM;

    private final ProtocolChatBridge bridge;
    private final ObjectMapper objectMapper;

    @PostMapping("/v1/messages")
    public ResponseEntity<?> messages(@RequestBody JsonNode body,
                                      HttpServletRequest request,
                                      HttpServletResponse response) {
        try {
            String model = textOr(body.path("model"), "auto");
            boolean stream = body.path("stream").asBoolean(false);
            ChatRequest chatRequest = chatRequest(body, model);
            ChatResponse chatResponse = bridge.complete(chatRequest, request, response);
            if (!stream) {
                return ResponseEntity.ok(messageObject(chatResponse, model));
            }
            return ResponseEntity.ok().contentType(EVENT_STREAM)
                    .body(messageEvents(chatResponse, model));
        } catch (ApiException exception) {
            return error(exception);
        }
    }

    private ChatRequest chatRequest(JsonNode body, String model) {
        List<Message> messages = new ArrayList<>();
        String system = systemText(body.path("system"));
        if (!system.isBlank()) {
            messages.add(Message.builder().role("system").content(system).build());
        }
        JsonNode sourceMessages = body.path("messages");
        if (!sourceMessages.isArray() || sourceMessages.isEmpty()) {
            throw ApiException.badRequest("messages 不能为空");
        }
        for (JsonNode item : sourceMessages) {
            appendAnthropicMessage(messages, item);
        }
        String sessionId = textOr(body.path("metadata").path("session_id"), "");
        if (sessionId.isBlank()) {
            sessionId = textOr(body.path("metadata").path("user_id"), "");
        }
        return ChatRequest.builder()
                .model(model)
                .messages(messages)
                .sessionId(sessionId)
                .maxTokens(intOrNull(body.path("max_tokens")))
                .temperature(doubleOrNull(body.path("temperature")))
                .tools(anthropicTools(body.path("tools")))
                .stream(false)
                .build();
    }

    private void appendAnthropicMessage(List<Message> messages, JsonNode item) {
        String role = item.path("role").asText("user");
        role = "assistant".equalsIgnoreCase(role) ? "assistant" : "user";
        JsonNode content = item.path("content");
        if (content.isTextual()) {
            messages.add(Message.builder().role(role).content(content.asText()).build());
            return;
        }
        StringBuilder text = new StringBuilder();
        List<ContentPart> parts = new ArrayList<>();
        List<ToolCall> toolCalls = new ArrayList<>();
        List<Message> toolResults = new ArrayList<>();
        if (content.isArray()) {
            for (JsonNode block : content) {
                String type = block.path("type").asText("");
                if ("text".equals(type)) {
                    appendText(text, block.path("text").asText(""));
                } else if ("image".equals(type)) {
                    ContentPart part = imagePart(block);
                    if (part != null) {
                        parts.add(part);
                    }
                } else if ("tool_use".equals(type)) {
                    toolCalls.add(ToolCall.builder()
                            .id(block.path("id").asText("toolu_" + UUID.randomUUID()))
                            .type("function")
                            .function(FunctionCall.builder()
                                    .name(block.path("name").asText(""))
                                    .arguments(json(block.path("input"))).build())
                            .build());
                } else if ("tool_result".equals(type)) {
                    toolResults.add(Message.builder().role("tool")
                            .toolCallId(block.path("tool_use_id").asText(""))
                            .content(blockText(block.path("content"))).build());
                } else if (block.path("text").isTextual()) {
                    appendText(text, block.path("text").asText());
                }
            }
        }
        String combined = text.toString();
        if (!combined.isBlank() || !parts.isEmpty() || (role.equals("assistant") && !toolCalls.isEmpty())) {
            Message.MessageBuilder builder = Message.builder().role(role).content(combined);
            if (!parts.isEmpty()) {
                builder.contentParts(parts);
            }
            if (!toolCalls.isEmpty()) {
                builder.toolCalls(toolCalls);
            }
            messages.add(builder.build());
        }
        messages.addAll(toolResults);
    }

    private ContentPart imagePart(JsonNode block) {
        JsonNode source = block.path("source");
        String type = source.path("type").asText("base64");
        if ("url".equals(type)) {
            String url = source.path("url").asText("");
            return url.isBlank() ? null : ContentPart.builder().type("image_url")
                    .imageUrl(ImageUrl.builder().url(url).build()).build();
        }
        String mediaType = source.path("media_type").asText("image/png");
        String data = source.path("data").asText("");
        if (data.isBlank()) {
            return null;
        }
        return ContentPart.builder().type("image_url")
                .imageUrl(ImageUrl.builder().url("data:" + mediaType + ";base64," + data).build()).build();
    }

    private List<Tool> anthropicTools(JsonNode tools) {
        if (!tools.isArray() || tools.isEmpty()) {
            return null;
        }
        List<Tool> result = new ArrayList<>();
        for (JsonNode node : tools) {
            String name = node.path("name").asText("");
            if (name.isBlank()) {
                continue;
            }
            result.add(Tool.builder().type("function")
                    .function(Function.builder()
                            .name(name)
                            .description(node.path("description").asText(""))
                            .parameters(parameters(node.path("input_schema")))
                            .build())
                    .build());
        }
        return result.isEmpty() ? null : result;
    }

    private Map<String, Object> messageObject(ChatResponse response, String requestedModel) {
        String model = bridge.responseModel(response, requestedModel);
        String text = bridge.text(response);
        List<ToolCall> calls = bridge.toolCalls(response);
        List<Map<String, Object>> content = new ArrayList<>();
        if (!text.isBlank() || calls.isEmpty()) {
            content.add(Map.of("type", "text", "text", text));
        }
        for (ToolCall call : calls) {
            content.add(Map.of(
                    "type", "tool_use",
                    "id", call.getId(),
                    "name", call.getFunction() == null ? "" : call.getFunction().getName(),
                    "input", toolInput(call.getFunction() == null ? "{}" : call.getFunction().getArguments())));
        }
        Usage usage = bridge.usage(response);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", "msg_" + UUID.randomUUID().toString().replace("-", ""));
        result.put("type", "message");
        result.put("role", "assistant");
        result.put("model", model);
        result.put("content", content);
        result.put("stop_reason", calls.isEmpty() ? anthropicStopReason(bridge.finishReason(response)) : "tool_use");
        result.put("stop_sequence", null);
        result.put("usage", Map.of(
                "input_tokens", intValue(usage.getPromptTokens()),
                "output_tokens", intValue(usage.getCompletionTokens())));
        result.put("x_relay", response == null ? Map.of() : response.getXRelay());
        return result;
    }

    private String messageEvents(ChatResponse response, String requestedModel) {
        String model = bridge.responseModel(response, requestedModel);
        String text = bridge.text(response);
        List<ToolCall> calls = bridge.toolCalls(response);
        Usage usage = bridge.usage(response);
        String messageId = "msg_" + UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> initialMessage = new LinkedHashMap<>();
        initialMessage.put("id", messageId);
        initialMessage.put("type", "message");
        initialMessage.put("role", "assistant");
        initialMessage.put("model", model);
        initialMessage.put("content", List.of());
        initialMessage.put("stop_reason", null);
        initialMessage.put("stop_sequence", null);
        initialMessage.put("usage", Map.of("input_tokens", intValue(usage.getPromptTokens()),
                "output_tokens", 0));
        StringBuilder sse = new StringBuilder();
        event(sse, "message_start", Map.of("type", "message_start", "message", initialMessage));
        int index = 0;
        if (!text.isBlank() || calls.isEmpty()) {
            event(sse, "content_block_start", Map.of("type", "content_block_start", "index", index,
                    "content_block", Map.of("type", "text", "text", "")));
            event(sse, "content_block_delta", Map.of("type", "content_block_delta", "index", index,
                    "delta", Map.of("type", "text_delta", "text", text)));
            event(sse, "content_block_stop", Map.of("type", "content_block_stop", "index", index));
            index++;
        }
        for (ToolCall call : calls) {
            String arguments = call.getFunction() == null ? "{}" : call.getFunction().getArguments();
            event(sse, "content_block_start", Map.of("type", "content_block_start", "index", index,
                    "content_block", Map.of("type", "tool_use", "id", call.getId(),
                            "name", call.getFunction() == null ? "" : call.getFunction().getName(),
                            "input", Map.of())));
            event(sse, "content_block_delta", Map.of("type", "content_block_delta", "index", index,
                    "delta", Map.of("type", "input_json_delta", "partial_json", arguments)));
            event(sse, "content_block_stop", Map.of("type", "content_block_stop", "index", index));
            index++;
        }
        event(sse, "message_delta", Map.of("type", "message_delta",
                "delta", Map.of("stop_reason", calls.isEmpty()
                        ? anthropicStopReason(bridge.finishReason(response)) : "tool_use",
                        "stop_sequence", ""),
                "usage", Map.of("output_tokens", intValue(usage.getCompletionTokens()))));
        event(sse, "message_stop", Map.of("type", "message_stop"));
        return sse.toString();
    }

    private String systemText(JsonNode system) {
        if (system.isTextual()) {
            return system.asText();
        }
        return blockText(system);
    }

    private String blockText(JsonNode content) {
        if (content.isTextual()) {
            return content.asText();
        }
        if (content.isArray()) {
            List<String> values = new ArrayList<>();
            content.forEach(item -> {
                if (item.isTextual()) {
                    values.add(item.asText());
                } else if (item.path("text").isTextual()) {
                    values.add(item.path("text").asText());
                }
            });
            return String.join("\n", values);
        }
        return "";
    }

    private Object toolInput(String arguments) {
        try {
            JsonNode node = objectMapper.readTree(arguments == null || arguments.isBlank() ? "{}" : arguments);
            return node != null && node.isObject() ? node : Map.of();
        } catch (Exception exception) {
            return Map.of();
        }
    }

    private String anthropicStopReason(String finishReason) {
        if ("length".equalsIgnoreCase(finishReason)) {
            return "max_tokens";
        }
        if ("tool_calls".equalsIgnoreCase(finishReason) || "function_call".equalsIgnoreCase(finishReason)) {
            return "tool_use";
        }
        return "end_turn";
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

    private void appendText(StringBuilder builder, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (builder.length() > 0) {
            builder.append('\n');
        }
        builder.append(text);
    }

    private void event(StringBuilder sse, String name, Map<String, Object> data) {
        sse.append("event: ").append(name).append('\n')
                .append("data: ").append(json(data)).append("\n\n");
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            return "{}";
        }
    }

    private ResponseEntity<Map<String, Object>> error(ApiException exception) {
        String type = switch (exception.getStatus().value()) {
            case 401 -> "authentication_error";
            case 403 -> "permission_error";
            case 404 -> "not_found_error";
            case 429 -> "rate_limit_error";
            default -> exception.getStatus().is5xxServerError() ? "api_error" : "invalid_request_error";
        };
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "error");
        body.put("error", Map.of("type", type, "message", exception.getMessage()));
        return ResponseEntity.status(exception.getStatus()).body(body);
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
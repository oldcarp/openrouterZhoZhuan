package com.openrouter.relay.api.controller.compat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.api.controller.ChatController;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.Function;
import com.openrouter.relay.model.FunctionCall;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Tool;
import com.openrouter.relay.model.ToolCall;
import com.openrouter.relay.model.Usage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class OpenAiCompatibilityController {

    private static final MediaType EVENT_STREAM = MediaType.TEXT_EVENT_STREAM;

    private final ChatController chatController;
    private final ProtocolChatBridge bridge;
    private final ObjectMapper objectMapper;

    @PostMapping("/v1/responses")
    public ResponseEntity<?> responses(@RequestBody JsonNode body,
                                       HttpServletRequest request,
                                       HttpServletResponse response) {
        return handleResponses(body, null, request, response);
    }

    @PostMapping("/openai/deployments/{deployment}/responses")
    public ResponseEntity<?> azureResponses(@PathVariable String deployment,
                                            @RequestBody JsonNode body,
                                            HttpServletRequest request,
                                            HttpServletResponse response) {
        return handleResponses(body, deployment, request, response);
    }

    @PostMapping("/v1/completions")
    public ResponseEntity<?> completions(@RequestBody JsonNode body,
                                         HttpServletRequest request,
                                         HttpServletResponse response) {
        return handleCompletions(body, null, request, response);
    }

    @PostMapping("/openai/deployments/{deployment}/completions")
    public ResponseEntity<?> azureCompletions(@PathVariable String deployment,
                                              @RequestBody JsonNode body,
                                              HttpServletRequest request,
                                              HttpServletResponse response) {
        return handleCompletions(body, deployment, request, response);
    }

    @PostMapping("/openai/deployments/{deployment}/chat/completions")
    public Object azureChatCompletions(@PathVariable String deployment,
                                       @RequestBody ChatRequest request,
                                       HttpServletRequest httpRequest,
                                       HttpServletResponse response) {
        if (request.getModel() == null || request.getModel().isBlank()) {
            request.setModel(deployment);
        }
        return chatController.completions(request, httpRequest, response);
    }

    private ResponseEntity<?> handleResponses(JsonNode body, String deployment,
                                              HttpServletRequest request,
                                              HttpServletResponse response) {
        try {
            String model = textOr(body.path("model"), deployment == null ? "auto" : deployment);
            boolean stream = body.path("stream").asBoolean(false);
            ChatRequest chatRequest = responsesRequest(body, model);
            ChatResponse chatResponse = bridge.complete(chatRequest, request, response);
            Map<String, Object> responseObject = responsesObject(chatResponse, model);
            if (!stream) {
                return ResponseEntity.ok(responseObject);
            }
            String sse = responsesEvents(chatResponse, responseObject);
            return ResponseEntity.ok().contentType(EVENT_STREAM).body(sse);
        } catch (ApiException exception) {
            return error(exception);
        }
    }

    private ResponseEntity<?> handleCompletions(JsonNode body, String deployment,
                                                HttpServletRequest request,
                                                HttpServletResponse response) {
        try {
            String model = textOr(body.path("model"), deployment == null ? "auto" : deployment);
            boolean stream = body.path("stream").asBoolean(false);
            ChatRequest chatRequest = ChatRequest.builder()
                    .model(model)
                    .messages(List.of(Message.builder().role("user")
                            .content(promptText(body.path("prompt"))).build()))
                    .sessionId(sessionId(body))
                    .maxTokens(intOrNull(body.path("max_tokens"),
                            intOrNull(body.path("max_completion_tokens"), null)))
                    .temperature(doubleOrNull(body.path("temperature")))
                    .stream(false)
                    .build();
            ChatResponse chatResponse = bridge.complete(chatRequest, request, response);
            Map<String, Object> completion = completionObject(chatResponse, model);
            if (!stream) {
                return ResponseEntity.ok(completion);
            }
            Map<String, Object> chunk = new LinkedHashMap<>(completion);
            chunk.put("object", "text_completion");
            chunk.put("choices", List.of(Map.of(
                    "text", bridge.text(chatResponse),
                    "index", 0,
                    "logprobs", Map.of(),
                    "finish_reason", bridge.finishReason(chatResponse))));
            String payload = json(chunk);
            return ResponseEntity.ok().contentType(EVENT_STREAM)
                    .body("data: " + payload + "\n\ndata: [DONE]\n\n");
        } catch (ApiException exception) {
            return error(exception);
        }
    }

    private ChatRequest responsesRequest(JsonNode body, String model) {
        List<Message> messages = new ArrayList<>();
        String instructions = textOr(body.path("instructions"), "");
        if (!instructions.isBlank()) {
            messages.add(Message.builder().role("system").content(instructions).build());
        }
        JsonNode input = body.path("input");
        if (input.isTextual()) {
            messages.add(Message.builder().role("user").content(input.asText()).build());
        } else if (input.isArray()) {
            for (JsonNode item : input) {
                if (item.isTextual()) {
                    messages.add(Message.builder().role("user").content(item.asText()).build());
                } else if (item.isObject()) {
                    appendResponsesItem(messages, item);
                }
            }
        }
        if (messages.isEmpty()) {
            messages.add(Message.builder().role("user").content("").build());
        }
        return ChatRequest.builder()
                .model(model)
                .messages(messages)
                .sessionId(sessionId(body))
                .maxTokens(intOrNull(body.path("max_output_tokens"), null))
                .temperature(doubleOrNull(body.path("temperature")))
                .tools(responsesTools(body.path("tools")))
                .stream(false)
                .build();
    }

    private void appendResponsesItem(List<Message> messages, JsonNode item) {
        String type = item.path("type").asText("");
        if ("function_call".equals(type)) {
            ToolCall call = ToolCall.builder()
                    .id(item.path("call_id").asText("call_" + UUID.randomUUID()))
                    .type("function")
                    .function(FunctionCall.builder()
                            .name(item.path("name").asText(""))
                            .arguments(item.path("arguments").asText("{}"))
                            .build())
                    .build();
            messages.add(Message.builder().role("assistant").content("")
                    .toolCalls(List.of(call)).build());
            return;
        }
        if ("function_call_output".equals(type)) {
            messages.add(Message.builder().role("tool")
                    .toolCallId(item.path("call_id").asText(""))
                    .content(textFromContent(item.path("output"))).build());
            return;
        }
        String role = item.path("role").asText("user");
        if ("developer".equalsIgnoreCase(role)) {
            role = "system";
        }
        String content = textFromContent(item.path("content"));
        messages.add(Message.builder().role(role).content(content).build());
    }

    private List<Tool> responsesTools(JsonNode tools) {
        if (!tools.isArray() || tools.isEmpty()) {
            return null;
        }
        List<Tool> result = new ArrayList<>();
        for (JsonNode node : tools) {
            JsonNode function = node.path("function").isObject() ? node.path("function") : node;
            String name = function.path("name").asText("");
            if (name.isBlank()) {
                continue;
            }
            result.add(Tool.builder().type("function")
                    .function(Function.builder()
                            .name(name)
                            .description(function.path("description").asText(""))
                            .parameters(parameters(function.path("parameters")))
                            .build())
                    .build());
        }
        return result.isEmpty() ? null : result;
    }

    private Map<String, Object> responsesObject(ChatResponse response, String requestedModel) {
        String relaySession = response != null && response.getXRelay() != null
                ? response.getXRelay().getSessionId() : null;
        String id = relaySession != null && !relaySession.isBlank()
                ? "resp_" + relaySession
                : "resp_" + UUID.randomUUID().toString().replace("-", "");
        String usedModel = bridge.responseModel(response, requestedModel);
        List<Map<String, Object>> output = new ArrayList<>();
        String text = bridge.text(response);
        List<ToolCall> calls = bridge.toolCalls(response);
        if (!text.isBlank() || calls.isEmpty()) {
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("id", "msg_" + UUID.randomUUID().toString().replace("-", ""));
            message.put("type", "message");
            message.put("status", "completed");
            message.put("role", "assistant");
            message.put("content", List.of(Map.of("type", "output_text", "text", text, "annotations", List.of())));
            output.add(message);
        }
        for (ToolCall call : calls) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", "fc_" + UUID.randomUUID().toString().replace("-", ""));
            item.put("type", "function_call");
            item.put("status", "completed");
            item.put("call_id", call.getId());
            item.put("name", call.getFunction() == null ? "" : call.getFunction().getName());
            item.put("arguments", call.getFunction() == null ? "{}" : call.getFunction().getArguments());
            output.add(item);
        }
        Usage usage = bridge.usage(response);
        Map<String, Object> usageMap = new LinkedHashMap<>();
        usageMap.put("input_tokens", intValue(usage.getPromptTokens()));
        usageMap.put("output_tokens", intValue(usage.getCompletionTokens()));
        usageMap.put("total_tokens", intValue(usage.getTotalTokens()));
        usageMap.put("input_tokens_details", Map.of("cached_tokens", 0));
        usageMap.put("output_tokens_details", Map.of("reasoning_tokens", 0));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("object", "response");
        result.put("created_at", Instant.now().getEpochSecond());
        result.put("status", "completed");
        result.put("model", usedModel);
        result.put("output", output);
        result.put("output_text", text);
        result.put("usage", usageMap);
        result.put("x_relay", response == null ? Map.of() : response.getXRelay());
        return result;
    }

    private String responsesEvents(ChatResponse response, Map<String, Object> completed) {
        String responseId = String.valueOf(completed.get("id"));
        String model = String.valueOf(completed.get("model"));
        Map<String, Object> inProgress = new LinkedHashMap<>(completed);
        inProgress.put("status", "in_progress");
        inProgress.put("output", List.of());
        StringBuilder sse = new StringBuilder();
        event(sse, "response.created", Map.of("type", "response.created", "response", inProgress));
        event(sse, "response.in_progress", Map.of("type", "response.in_progress", "response", inProgress));
        int index = 0;
        String text = bridge.text(response);
        List<ToolCall> calls = bridge.toolCalls(response);
        if (!text.isBlank() || calls.isEmpty()) {
            Map<String, Object> message = new LinkedHashMap<>();
            String messageId = "msg_" + UUID.randomUUID().toString().replace("-", "");
            message.put("id", messageId);
            message.put("type", "message");
            message.put("status", "in_progress");
            message.put("role", "assistant");
            message.put("content", List.of());
            event(sse, "response.output_item.added", Map.of(
                    "type", "response.output_item.added", "output_index", index, "item", message));
            event(sse, "response.content_part.added", Map.of(
                    "type", "response.content_part.added", "item_id", messageId,
                    "output_index", index, "content_index", 0,
                    "part", Map.of("type", "output_text", "text", "", "annotations", List.of())));
            event(sse, "response.output_text.delta", Map.of(
                    "type", "response.output_text.delta", "item_id", messageId,
                    "output_index", index, "content_index", 0, "delta", text));
            event(sse, "response.output_text.done", Map.of(
                    "type", "response.output_text.done", "item_id", messageId,
                    "output_index", index, "content_index", 0, "text", text));
            event(sse, "response.content_part.done", Map.of(
                    "type", "response.content_part.done", "item_id", messageId,
                    "output_index", index, "content_index", 0,
                    "part", Map.of("type", "output_text", "text", text, "annotations", List.of())));
            Map<String, Object> done = new LinkedHashMap<>(message);
            done.put("status", "completed");
            done.put("content", List.of(Map.of("type", "output_text", "text", text, "annotations", List.of())));
            event(sse, "response.output_item.done", Map.of(
                    "type", "response.output_item.done", "output_index", index, "item", done));
            index++;
        }
        for (ToolCall call : calls) {
            String itemId = "fc_" + UUID.randomUUID().toString().replace("-", "");
            String arguments = call.getFunction() == null ? "{}" : call.getFunction().getArguments();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", itemId);
            item.put("type", "function_call");
            item.put("status", "in_progress");
            item.put("call_id", call.getId());
            item.put("name", call.getFunction() == null ? "" : call.getFunction().getName());
            item.put("arguments", "");
            event(sse, "response.output_item.added", Map.of(
                    "type", "response.output_item.added", "output_index", index, "item", item));
            event(sse, "response.function_call_arguments.delta", Map.of(
                    "type", "response.function_call_arguments.delta", "item_id", itemId,
                    "output_index", index, "delta", arguments));
            event(sse, "response.function_call_arguments.done", Map.of(
                    "type", "response.function_call_arguments.done", "item_id", itemId,
                    "output_index", index, "arguments", arguments));
            item.put("status", "completed");
            item.put("arguments", arguments);
            event(sse, "response.output_item.done", Map.of(
                    "type", "response.output_item.done", "output_index", index, "item", item));
            index++;
        }
        event(sse, "response.completed", Map.of("type", "response.completed", "response", completed));
        return sse.toString();
    }

    private Map<String, Object> completionObject(ChatResponse response, String requestedModel) {
        Usage usage = bridge.usage(response);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", "cmpl-" + UUID.randomUUID().toString().replace("-", ""));
        result.put("object", "text_completion");
        result.put("created", Instant.now().getEpochSecond());
        result.put("model", bridge.responseModel(response, requestedModel));
        result.put("choices", List.of(Map.of(
                "text", bridge.text(response),
                "index", 0,
                "logprobs", Map.of(),
                "finish_reason", bridge.finishReason(response))));
        result.put("usage", Map.of(
                "prompt_tokens", intValue(usage.getPromptTokens()),
                "completion_tokens", intValue(usage.getCompletionTokens()),
                "total_tokens", intValue(usage.getTotalTokens())));
        result.put("x_relay", response == null ? Map.of() : response.getXRelay());
        return result;
    }

    private String promptText(JsonNode prompt) {
        if (prompt.isTextual()) {
            return prompt.asText();
        }
        if (prompt.isArray()) {
            List<String> parts = new ArrayList<>();
            prompt.forEach(item -> parts.add(item.isTextual() ? item.asText() : item.toString()));
            return String.join("\n", parts);
        }
        return prompt == null || prompt.isMissingNode() ? "" : prompt.toString();
    }

    private String textFromContent(JsonNode content) {
        if (content == null || content.isMissingNode() || content.isNull()) {
            return "";
        }
        if (content.isTextual()) {
            return content.asText();
        }
        if (content.isArray()) {
            List<String> parts = new ArrayList<>();
            for (JsonNode item : content) {
                if (item.isTextual()) {
                    parts.add(item.asText());
                } else if (item.isObject()) {
                    String text = item.path("text").asText("");
                    if (!text.isBlank()) {
                        parts.add(text);
                    }
                }
            }
            return String.join("\n", parts);
        }
        return content.isObject() ? content.path("text").asText(content.toString()) : content.toString();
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

    private String sessionId(JsonNode body) {
        String direct = textOr(body.path("session_id"), "");
        if (!direct.isBlank()) {
            return direct;
        }
        String metadata = textOr(body.path("metadata").path("session_id"), "");
        if (!metadata.isBlank()) {
            return metadata;
        }
        String previous = textOr(body.path("previous_response_id"), "");
        if (previous.startsWith("resp_") && previous.length() > 5) {
            return previous.substring(5);
        }
        return "";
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
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", exception.getMessage());
        error.put("type", exception.getCode());
        error.put("code", exception.getCode());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error);
        return ResponseEntity.status(exception.getStatus()).body(body);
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
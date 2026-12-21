package com.openrouter.relay.api.controller.compat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.FunctionCall;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ToolCall;
import com.openrouter.relay.model.Usage;
import com.openrouter.relay.model.XRelay;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AnthropicCompatibilityControllerTest {

    private final ProtocolChatBridge bridge = mock(ProtocolChatBridge.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AnthropicCompatibilityController controller =
            new AnthropicCompatibilityController(bridge, objectMapper);

    @Test
    void mapsAnthropicMessagesToolsAndToolResults() throws Exception {
        ToolCall call = ToolCall.builder().id("toolu_1").type("function")
                .function(FunctionCall.builder().name("lookup").arguments("{\"q\":\"x\"}").build()).build();
        ChatResponse response = response("done", List.of(call));
        when(bridge.complete(any(), any(), any())).thenReturn(response);
        when(bridge.responseModel(any(), any())).thenReturn("selected-model");
        when(bridge.text(any())).thenReturn("done");
        when(bridge.toolCalls(any())).thenReturn(List.of(call));
        when(bridge.usage(any())).thenReturn(new Usage(12, 8, 20));
        when(bridge.finishReason(any())).thenReturn("tool_calls");
        JsonNode body = objectMapper.readTree("""
                {"model":"claude-sonnet-4","max_tokens":100,"system":[{"type":"text","text":"sys"}],
                 "messages":[{"role":"user","content":"hi"},
                   {"role":"assistant","content":[{"type":"tool_use","id":"toolu_1","name":"lookup","input":{"q":"x"}}]},
                   {"role":"user","content":[{"type":"tool_result","tool_use_id":"toolu_1","content":"result"}]}],
                 "tools":[{"name":"lookup","description":"d","input_schema":{"type":"object"}}]}
                """);

        ResponseEntity<?> result = controller.messages(body,
                new MockHttpServletRequest(), new MockHttpServletResponse());

        ArgumentCaptor<ChatRequest> captured = ArgumentCaptor.forClass(ChatRequest.class);
        verify(bridge).complete(captured.capture(), any(), any());
        assertThat(captured.getValue().getModel()).isEqualTo("claude-sonnet-4");
        assertThat(captured.getValue().getMessages()).extracting(Message::getRole)
                .containsExactly("system", "user", "assistant", "tool");
        assertThat(captured.getValue().getTools()).singleElement()
                .satisfies(tool -> assertThat(tool.getFunction().getName()).isEqualTo("lookup"));
        Map<?, ?> message = (Map<?, ?>) result.getBody();
        assertThat(message.get("type")).isEqualTo("message");
        assertThat(message.get("stop_reason")).isEqualTo("tool_use");
        assertThat(((List<?>) message.get("content")).get(0).toString()).contains("done");
        assertThat(((List<?>) message.get("content")).get(1).toString()).contains("tool_use");
    }

    @Test
    void streamsAnthropicMessageEvents() throws Exception {
        when(bridge.complete(any(), any(), any())).thenReturn(response("hello", List.of()));
        when(bridge.responseModel(any(), any())).thenReturn("selected-model");
        when(bridge.text(any())).thenReturn("hello");
        when(bridge.toolCalls(any())).thenReturn(List.of());
        when(bridge.usage(any())).thenReturn(new Usage(10, 5, 15));
        when(bridge.finishReason(any())).thenReturn("stop");
        JsonNode body = objectMapper.readTree("{\"model\":\"claude\",\"max_tokens\":10,\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");

        ResponseEntity<?> result = controller.messages(body,
                new MockHttpServletRequest(), new MockHttpServletResponse());

        assertThat(result.getHeaders().getContentType().toString()).contains("text/event-stream");
        assertThat((String) result.getBody())
                .contains("event: message_start")
                .contains("event: content_block_delta")
                .contains("event: message_stop")
                .contains("hello");
    }

    private ChatResponse response(String text, List<ToolCall> calls) {
        return ChatResponse.builder().id("cmpl-1").model("selected")
                .choices(List.of(com.openrouter.relay.model.Choice.builder().index(0)
                        .message(Message.builder().role("assistant").content(text).toolCalls(calls).build())
                        .finishReason(calls.isEmpty() ? "stop" : "tool_calls").build()))
                .usage(new Usage(12, 8, 20))
                .xRelay(XRelay.builder().modelUsed("selected").upstreamModel("selected").build())
                .build();
    }
}

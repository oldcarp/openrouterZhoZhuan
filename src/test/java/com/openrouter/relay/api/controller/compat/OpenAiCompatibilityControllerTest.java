package com.openrouter.relay.api.controller.compat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.api.controller.ChatController;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.Choice;
import com.openrouter.relay.model.Message;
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
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OpenAiCompatibilityControllerTest {

    private final ChatController chatController = mock(ChatController.class);
    private final ProtocolChatBridge bridge = mock(ProtocolChatBridge.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final OpenAiCompatibilityController controller =
            new OpenAiCompatibilityController(chatController, bridge, objectMapper);

    @Test
    void servesResponsesApiAndMapsInputInstructionsAndTools() throws Exception {
        when(bridge.complete(any(), any(), any())).thenReturn(response("selected-model", "hello"));
        stubBridge("hello");
        JsonNode body = objectMapper.readTree("""
                {"model":"gpt-5-codex","previous_response_id":"resp_prev-1","instructions":"be concise","input":[{"role":"user","content":[{"type":"input_text","text":"hi"}]}],"tools":[{"type":"function","name":"lookup","description":"d","parameters":{"type":"object"}}]}
                """);

        ResponseEntity<?> response = controller.responses(body,
                new MockHttpServletRequest(), new MockHttpServletResponse());

        ArgumentCaptor<ChatRequest> captured = ArgumentCaptor.forClass(ChatRequest.class);
        verify(bridge).complete(captured.capture(), any(), any());
        assertThat(captured.getValue().getModel()).isEqualTo("gpt-5-codex");
        assertThat(captured.getValue().getSessionId()).isEqualTo("prev-1");
        assertThat(captured.getValue().getMessages()).extracting(Message::getRole)
                .containsExactly("system", "user");
        assertThat(captured.getValue().getMessages()).extracting(Message::getContent)
                .containsExactly("be concise", "hi");
        assertThat(captured.getValue().getTools()).singleElement()
                .satisfies(tool -> assertThat(tool.getFunction().getName()).isEqualTo("lookup"));
        Map<?, ?> result = (Map<?, ?>) response.getBody();
        assertThat(result.get("object")).isEqualTo("response");
        assertThat(result.get("output_text")).isEqualTo("hello");
        assertThat(result.get("model")).isEqualTo("selected-model");
        assertThat(((List<?>) result.get("output"))).hasSize(1);
    }

    @Test
    void streamsResponsesApiAsOpenAiEvents() throws Exception {
        when(bridge.complete(any(), any(), any())).thenReturn(response("selected-model", "hello"));
        when(bridge.text(any())).thenReturn("hello");
        when(bridge.toolCalls(any())).thenReturn(List.of());
        when(bridge.usage(any())).thenReturn(new Usage(10, 5, 15));
        when(bridge.responseModel(any(), any())).thenReturn("selected-model");
        JsonNode body = objectMapper.readTree("{\"model\":\"gpt-5\",\"input\":\"hi\",\"stream\":true}");

        ResponseEntity<?> response = controller.responses(body,
                new MockHttpServletRequest(), new MockHttpServletResponse());

        assertThat(response.getHeaders().getContentType().toString()).contains("text/event-stream");
        assertThat((String) response.getBody())
                .contains("event: response.created")
                .contains("event: response.output_text.delta")
                .contains("event: response.completed")
                .contains("hello");
    }

    @Test
    void servesLegacyCompletionsAndAzureAlias() throws Exception {
        when(bridge.complete(any(), any(), any())).thenReturn(response("selected-model", "legacy"));
        stubBridge("legacy");
        JsonNode body = objectMapper.readTree("{\"model\":\"gpt-3.5-turbo-instruct\",\"prompt\":\"hello\"}");

        ResponseEntity<?> response = controller.completions(body,
                new MockHttpServletRequest(), new MockHttpServletResponse());
        Map<?, ?> result = (Map<?, ?>) response.getBody();
        assertThat(result.get("object")).isEqualTo("text_completion");
        assertThat(((List<?>) result.get("choices")).get(0).toString()).contains("legacy");

        when(chatController.completions(any(), any(), any())).thenReturn(response("azure", "ok"));
        ChatRequest azure = ChatRequest.builder().messages(List.of(Message.builder().role("user").content("hi").build())).build();
        controller.azureChatCompletions("gpt-4o", azure, new MockHttpServletRequest(),
                new MockHttpServletResponse());
        verify(chatController).completions(any(), any(), any());
        assertThat(azure.getModel()).isEqualTo("gpt-4o");
    }

    private void stubBridge(String text) {
        when(bridge.text(any())).thenReturn(text);
        when(bridge.toolCalls(any())).thenReturn(List.of());
        when(bridge.usage(any())).thenReturn(new Usage(10, 5, 15));
        when(bridge.responseModel(any(), any())).thenReturn("selected-model");
        when(bridge.finishReason(any())).thenReturn("stop");
    }

    private ChatResponse response(String model, String text) {
        return ChatResponse.builder().id("cmpl-1").model(model)
                .choices(List.of(Choice.builder().index(0)
                        .message(Message.builder().role("assistant").content(text).build())
                        .finishReason("stop").build()))
                .usage(new Usage(10, 5, 15))
                .xRelay(XRelay.builder().modelUsed(model).upstreamModel(model).switched(false).build())
                .build();
    }
}

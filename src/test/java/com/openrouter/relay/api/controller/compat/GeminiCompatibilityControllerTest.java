package com.openrouter.relay.api.controller.compat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.Choice;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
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

class GeminiCompatibilityControllerTest {

    private final ProtocolChatBridge bridge = mock(ProtocolChatBridge.class);
    private final ModelRegistry registry = mock(ModelRegistry.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final GeminiCompatibilityController controller =
            new GeminiCompatibilityController(bridge, registry, objectMapper);

    @Test
    void listsModelsInGeminiFormat() {
        when(registry.listEnabled()).thenReturn(List.of(ModelInfo.builder().id("free-model")
                .name("Free Model").modality("text").contextLength(8_000L).build()));

        Map<String, Object> result = controller.models();

        assertThat((List<?>) result.get("models")).singleElement().satisfies(item -> {
            Map<?, ?> model = (Map<?, ?>) item;
            assertThat(model.get("name")).isEqualTo("models/free-model");
            assertThat((List<String>) model.get("supportedGenerationMethods")).contains("generateContent");
        });
    }

    @Test
    void servesGenerateContentAndSseStream() throws Exception {
        when(bridge.complete(any(), any(), any())).thenReturn(response("gemini answer"));
        when(bridge.responseModel(any(), any())).thenReturn("selected-model");
        when(bridge.text(any())).thenReturn("gemini answer");
        when(bridge.toolCalls(any())).thenReturn(List.of());
        when(bridge.usage(any())).thenReturn(new Usage(20, 10, 30));
        when(bridge.finishReason(any())).thenReturn("stop");
        JsonNode body = objectMapper.readTree("""
                {"systemInstruction":{"parts":[{"text":"sys"}]},
                 "contents":[{"role":"user","parts":[{"text":"hello"}]}],
                 "generationConfig":{"maxOutputTokens":64,"temperature":0.2},
                 "tools":[{"functionDeclarations":[{"name":"lookup","description":"d","parameters":{"type":"object"}}]}]}
                """);

        ResponseEntity<?> result = controller.generateContent("gemini-2.5-flash", body,
                new MockHttpServletRequest(), new MockHttpServletResponse());

        ArgumentCaptor<ChatRequest> captured = ArgumentCaptor.forClass(ChatRequest.class);
        verify(bridge).complete(captured.capture(), any(), any());
        assertThat(captured.getValue().getModel()).isEqualTo("models/gemini-2.5-flash");
        assertThat(captured.getValue().getMessages()).extracting(Message::getRole)
                .containsExactly("system", "user");
        assertThat(captured.getValue().getMaxTokens()).isEqualTo(64);
        assertThat(captured.getValue().getTools()).singleElement()
                .satisfies(tool -> assertThat(tool.getFunction().getName()).isEqualTo("lookup"));
        Map<?, ?> response = (Map<?, ?>) result.getBody();
        assertThat(response.get("modelVersion")).isEqualTo("selected-model");
        assertThat(response.toString()).contains("gemini answer");
        assertThat(response.toString()).contains("promptTokenCount=20");

        ResponseEntity<?> stream = controller.streamGenerateContent("gemini-2.5-flash", body,
                "sse", new MockHttpServletRequest(), new MockHttpServletResponse());
        assertThat(stream.getHeaders().getContentType().toString()).contains("text/event-stream");
        assertThat((String) stream.getBody()).startsWith("data: ").contains("gemini answer");
    }

    private ChatResponse response(String text) {
        return ChatResponse.builder().id("cmpl-1").model("selected")
                .choices(List.of(Choice.builder().index(0)
                        .message(Message.builder().role("assistant").content(text).build())
                        .finishReason("stop").build()))
                .usage(new Usage(20, 10, 30))
                .xRelay(XRelay.builder().modelUsed("selected").upstreamModel("selected").build())
                .build();
    }
}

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

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OllamaCompatibilityControllerTest {

    private final ProtocolChatBridge bridge = mock(ProtocolChatBridge.class);
    private final ModelRegistry registry = mock(ModelRegistry.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final OllamaCompatibilityController controller =
            new OllamaCompatibilityController(bridge, registry, objectMapper);

    @Test
    void servesTagsVersionAndShow() {
        when(registry.listEnabled()).thenReturn(List.of(ModelInfo.builder().id("free-model")
                .modality("text").updatedAt(LocalDateTime.of(2026, 12, 21, 1, 0)).build()));
        when(registry.find("free-model")).thenReturn(java.util.Optional.of(
                ModelInfo.builder().id("free-model").modality("text").build()));

        Map<String, Object> tags = controller.tags();
        assertThat((List<?>) tags.get("models")).singleElement().satisfies(item -> {
            Map<?, ?> model = (Map<?, ?>) item;
            assertThat(model.get("name")).isEqualTo("free-model");
            assertThat(model.get("digest").toString()).startsWith("sha256:");
        });
        assertThat(controller.version().get("version")).isEqualTo("openrouter-relay-compatible");
        assertThat(controller.show(objectMapper.createObjectNode().put("model", "free-model"))
                .getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void servesOllamaChatAndNdjsonStreamWithImages() throws Exception {
        when(bridge.complete(any(), any(), any())).thenReturn(response("ollama answer"));
        when(bridge.responseModel(any(), any())).thenReturn("selected-model");
        when(bridge.text(any())).thenReturn("ollama answer");
        when(bridge.toolCalls(any())).thenReturn(List.of());
        when(bridge.usage(any())).thenReturn(new Usage(10, 4, 14));
        when(bridge.finishReason(any())).thenReturn("stop");
        JsonNode body = objectMapper.readTree("""
                {"model":"llama3.2","stream":false,"messages":[{"role":"user","content":"look","images":["YWJj"]}],
                 "options":{"temperature":0.3,"num_predict":64}}
                """);

        ResponseEntity<?> response = controller.chat(body,
                new MockHttpServletRequest(), new MockHttpServletResponse());

        ArgumentCaptor<ChatRequest> captured = ArgumentCaptor.forClass(ChatRequest.class);
        verify(bridge).complete(captured.capture(), any(), any());
        assertThat(captured.getValue().getMessages()).singleElement().satisfies(message -> {
            assertThat(message.getContent()).isEqualTo("look");
            assertThat(message.getContentParts()).singleElement()
                    .satisfies(part -> assertThat(part.getImageUrl().getUrl()).startsWith("data:image/png;base64,"));
        });
        assertThat(captured.getValue().getMaxTokens()).isEqualTo(64);
        Map<?, ?> result = (Map<?, ?>) response.getBody();
        assertThat(result.get("done")).isEqualTo(true);
        assertThat(result.toString()).contains("ollama answer").contains("eval_count=4");

        body = objectMapper.readTree("{\"model\":\"llama3.2\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");
        ResponseEntity<?> stream = controller.chat(body,
                new MockHttpServletRequest(), new MockHttpServletResponse());
        assertThat(stream.getHeaders().getContentType().toString()).contains("application/x-ndjson");
        assertThat((String) stream.getBody()).contains("ollama answer").contains("\"done\":true");
    }

    @Test
    void servesLegacyGenerateEndpoint() throws Exception {
        when(bridge.complete(any(), any(), any())).thenReturn(response("generated"));
        when(bridge.responseModel(any(), any())).thenReturn("selected-model");
        when(bridge.text(any())).thenReturn("generated");
        when(bridge.toolCalls(any())).thenReturn(List.of());
        when(bridge.usage(any())).thenReturn(new Usage(8, 3, 11));
        when(bridge.finishReason(any())).thenReturn("stop");
        JsonNode body = objectMapper.readTree("{\"model\":\"llama3.2\",\"prompt\":\"hello\",\"stream\":false}");

        ResponseEntity<?> response = controller.generate(body,
                new MockHttpServletRequest(), new MockHttpServletResponse());

        assertThat(response.getBody().toString()).contains("response=generated").contains("done=true");
    }

    private ChatResponse response(String text) {
        return ChatResponse.builder().id("cmpl-1").model("selected")
                .choices(List.of(Choice.builder().index(0)
                        .message(Message.builder().role("assistant").content(text).build())
                        .finishReason("stop").build()))
                .usage(new Usage(10, 4, 14))
                .xRelay(XRelay.builder().modelUsed("selected").upstreamModel("selected").build())
                .build();
    }
}

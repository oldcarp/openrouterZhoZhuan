package com.openrouter.relay.api.controller.compat;

import com.openrouter.relay.api.controller.ChatController;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.ToolCall;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProtocolChatBridgeTest {

    private final ChatController chatController = mock(ChatController.class);
    private final ModelRegistry registry = mock(ModelRegistry.class);
    private final RelayProperties properties = new RelayProperties();
    private final ProtocolChatBridge bridge = new ProtocolChatBridge(chatController, registry, properties);

    @Test
    void resolvesKnownModelAndAutoRoutesUnknownAliases() {
        when(registry.find("free-model")).thenReturn(Optional.of(
                ModelInfo.builder().id("free-model").enabled(true).chinaAvailable(true).build()));

        assertThat(bridge.resolveModel("free-model")).isEqualTo("free-model");
        assertThat(bridge.resolveModel("models/free-model")).isEqualTo("free-model");
        assertThat(bridge.resolveModel("gpt-5-codex")).isEqualTo("auto");
        assertThat(bridge.resolveModel("claude-sonnet-4")).isEqualTo("auto");
        assertThat(bridge.resolveModel(null)).isEqualTo("auto");

        properties.getCompat().setAutoRouteUnknownModels(false);
        assertThat(bridge.resolveModel("gpt-5-codex")).isEqualTo("gpt-5-codex");
    }

    @Test
    void delegatesCompletionWithAutoModelAndNonStreamingInternalFlag() {
        ChatResponse response = ChatResponse.builder().choices(List.of()).build();
        when(chatController.completions(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(response);
        ChatRequest request = ChatRequest.builder().model("gpt-4o").stream(true)
                .messages(List.of(Message.builder().role("user").content("hi").build())).build();

        ChatResponse result = bridge.complete(request, new MockHttpServletRequest(),
                new MockHttpServletResponse());

        assertThat(result).isSameAs(response);
        assertThat(request.getModel()).isEqualTo("auto");
        assertThat(request.getStream()).isFalse();
        verify(chatController).completions(org.mockito.ArgumentMatchers.same(request),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        assertThat(bridge.toolCalls(response)).isEmpty();
    }
}

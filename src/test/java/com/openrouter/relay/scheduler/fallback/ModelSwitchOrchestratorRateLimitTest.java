package com.openrouter.relay.scheduler.fallback;

import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ContextTrimmer;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.XRelay;
import com.openrouter.relay.metrics.RelayMetrics;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelSwitchOrchestratorRateLimitTest {

    @Test
    void marksModelRateLimitedAndSwitchesToFallback() {
        ProviderAdapter providerAdapter = mock(ProviderAdapter.class);
        ModelRegistry modelRegistry = mock(ModelRegistry.class);
        RelayMetrics metrics = mock(RelayMetrics.class);
        SwitchRecordRepository repository = mock(SwitchRecordRepository.class);
        SwitchRecorder switchRecorder = new SwitchRecorder(repository);
        ModelSwitchOrchestrator orchestrator =
                new ModelSwitchOrchestrator(providerAdapter, modelRegistry, metrics, switchRecorder, metrics);

        ModelInfo first = ModelInfo.builder().id("first").enabled(true).build();
        ModelInfo second = ModelInfo.builder().id("second").enabled(true).build();
        when(providerAdapter.chat(eq(first), org.mockito.ArgumentMatchers.any()))
                .thenThrow(ApiException.rateLimited("rate limited", 0L));
        ChatResponse secondResponse = ChatResponse.builder().xRelay(new XRelay()).build();
        when(providerAdapter.chat(eq(second), org.mockito.ArgumentMatchers.any())).thenReturn(secondResponse);

        ChatResponse response = orchestrator.execute(ChatRequest.builder().build(), List.of(first, second), "session");

        assertThat(response.getXRelay().getSwitched()).isTrue();
        verify(modelRegistry).updateRateLimit(eq("first"), org.mockito.ArgumentMatchers.any(LocalDateTime.class));
        verify(modelRegistry).clearRateLimit("second");
        verify(metrics).recordSwitch("first", "second");
    }

    @Test
    void trimsMessagesAgainstTheAttemptedModelContextBeforeCallingProvider() {
        ProviderAdapter providerAdapter = mock(ProviderAdapter.class);
        ModelRegistry modelRegistry = mock(ModelRegistry.class);
        RelayMetrics metrics = mock(RelayMetrics.class);
        SwitchRecorder switchRecorder = new SwitchRecorder(mock(SwitchRecordRepository.class));
        ModelSwitchOrchestrator orchestrator = new ModelSwitchOrchestrator(
                providerAdapter, modelRegistry, metrics, switchRecorder, metrics,
                new ContextTrimmer(), 2, 10);
        ModelInfo model = ModelInfo.builder().id("model").enabled(true).contextLength(512L).build();
        List<Message> captured = new ArrayList<>();
        when(providerAdapter.chat(eq(model), org.mockito.ArgumentMatchers.any(ChatRequest.class)))
                .thenAnswer(invocation -> {
                    ChatRequest attempt = invocation.getArgument(1);
                    captured.addAll(attempt.getMessages());
                    return ChatResponse.builder().xRelay(new XRelay()).build();
                });

        orchestrator.execute(ChatRequest.builder().messages(List.of(
                Message.builder().role("user").content("one").build(),
                Message.builder().role("assistant").content("two").build(),
                Message.builder().role("user").content("three").build(),
                Message.builder().role("user").content("four").build())).build(),
                List.of(model), "s-1");

        assertThat(captured).extracting(Message::getContent).containsExactly("three", "four");
    }
}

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
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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
        SwitchRecorder switchRecorder = mock(SwitchRecorder.class);
        ModelSwitchOrchestrator orchestrator =
                new ModelSwitchOrchestrator(providerAdapter, modelRegistry, metrics, switchRecorder, metrics);

        ModelInfo first = ModelInfo.builder().id("first").enabled(true).build();
        ModelInfo second = ModelInfo.builder().id("second").enabled(true).build();
        when(providerAdapter.chat(eq(first), any()))
                .thenThrow(ApiException.rateLimited("rate limited", 5L));
        ChatResponse secondResponse = ChatResponse.builder().xRelay(new XRelay()).build();
        when(providerAdapter.chat(eq(second), any())).thenReturn(secondResponse);

        ChatResponse response = orchestrator.execute(ChatRequest.builder().build(),
                List.of(first, second), "session", "key-1", "user-1");

        assertThat(response.getXRelay().getSwitched()).isTrue();
        verify(modelRegistry).updateRateLimit(eq("first"), any(LocalDateTime.class));
        verify(modelRegistry).clearRateLimit("second");
        verify(metrics).recordSwitch("first", "second");

        ArgumentCaptor<SwitchRecord> captor = ArgumentCaptor.forClass(SwitchRecord.class);
        verify(switchRecorder).record(captor.capture());
        SwitchRecord record = captor.getValue();
        assertThat(record.sessionId()).isEqualTo("session");
        assertThat(record.fromModel()).isEqualTo("first");
        assertThat(record.toModel()).isEqualTo("second");
        assertThat(record.reason()).isEqualTo("rate_limit");
        assertThat(record.status()).isEqualTo("success");
        assertThat(record.apiKeyId()).isEqualTo("key-1");
        assertThat(record.userId()).isEqualTo("user-1");
        assertThat(record.upstreamStatus()).isEqualTo(429);
        assertThat(record.errorType()).isEqualTo("rate_limited");
        assertThat(record.errorMessage()).isEqualTo("rate limited");
        assertThat(record.backoffMillis()).isEqualTo(5L);
        assertThat(record.retryCount()).isEqualTo(1);
    }

    @Test
    void switchesRegionBlockedModelAndRecordsReason() {
        ProviderAdapter providerAdapter = mock(ProviderAdapter.class);
        ModelRegistry modelRegistry = mock(ModelRegistry.class);
        RelayMetrics metrics = mock(RelayMetrics.class);
        SwitchRecorder switchRecorder = mock(SwitchRecorder.class);
        ModelSwitchOrchestrator orchestrator =
                new ModelSwitchOrchestrator(providerAdapter, modelRegistry, metrics, switchRecorder, metrics);
        ModelInfo first = ModelInfo.builder().id("first").enabled(true).build();
        ModelInfo second = ModelInfo.builder().id("second").enabled(true).build();
        when(providerAdapter.chat(eq(first), any()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "region_blocked", "模型区域限制"));
        when(providerAdapter.chat(eq(second), any()))
                .thenReturn(ChatResponse.builder().xRelay(new XRelay()).build());

        orchestrator.execute(ChatRequest.builder().build(), List.of(first, second), "session-r");

        ArgumentCaptor<SwitchRecord> captor = ArgumentCaptor.forClass(SwitchRecord.class);
        verify(switchRecorder).record(captor.capture());
        assertThat(captor.getValue().reason()).isEqualTo("region_blocked");
        assertThat(captor.getValue().upstreamStatus()).isEqualTo(403);
        assertThat(captor.getValue().retryCount()).isZero();
    }

    @Test
    void trimsMessagesAgainstTheAttemptedModelContextBeforeCallingProvider() {
        ProviderAdapter providerAdapter = mock(ProviderAdapter.class);
        ModelRegistry modelRegistry = mock(ModelRegistry.class);
        RelayMetrics metrics = mock(RelayMetrics.class);
        SwitchRecorder switchRecorder = mock(SwitchRecorder.class);
        ModelSwitchOrchestrator orchestrator = new ModelSwitchOrchestrator(
                providerAdapter, modelRegistry, metrics, switchRecorder, metrics,
                new ContextTrimmer(), 2, 10);
        ModelInfo model = ModelInfo.builder().id("model").enabled(true).contextLength(512L).build();
        List<Message> captured = new ArrayList<>();
        when(providerAdapter.chat(eq(model), any(ChatRequest.class)))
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
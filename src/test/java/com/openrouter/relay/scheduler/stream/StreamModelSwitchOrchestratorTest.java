package com.openrouter.relay.scheduler.stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.adapter.stream.StreamChunk;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ContextTrimmer;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.scheduler.fallback.SwitchRecord;
import com.openrouter.relay.scheduler.fallback.SwitchRecorder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StreamModelSwitchOrchestratorTest {

    @Test
    void switchesWhenFirstModelHasNoDelta() {
        RecordingAdapter adapter = new RecordingAdapter();
        StreamModelSwitchOrchestrator orchestrator = orchestrator(adapter);
        orchestrator.execute(request(), List.of(model("a"), model("b")), "s-1", "text", false, 0L, null);
        awaitCalls(adapter, 2);
    }

    @Test
    void doesNotSwitchAfterFirstDeltaIsCommitted() {
        RecordingAdapter adapter = new RecordingAdapter();
        adapter.firstDeltaCall = 1;
        orchestrator(adapter).execute(request(), List.of(model("a"), model("b")), "s-1", "text", false, 0L, null);
        awaitCalls(adapter, 1);
    }

    @Test
    void trimsMessagesAgainstEachAttemptedModelContext() {
        RecordingAdapter adapter = new RecordingAdapter();
        StreamModelSwitchOrchestrator orchestrator = new StreamModelSwitchOrchestrator(
                adapter, new ModelRegistry(null), new RelayMetrics(new SimpleMeterRegistry()),
                new SwitchRecorder(null), new ObjectMapper(), new ContextTrimmer(), 2, 10);
        ModelInfo model = ModelInfo.builder().id("a").modality("text").enabled(true)
                .healthScore(100D).contextLength(512L).build();
        ChatRequest request = ChatRequest.builder().stream(true).messages(List.of(
                Message.builder().role("user").content("one").build(),
                Message.builder().role("assistant").content("two").build(),
                Message.builder().role("user").content("three").build(),
                Message.builder().role("user").content("four").build())).build();

        orchestrator.execute(request, List.of(model), "s-1", "text", false, 0L, null);
        awaitCalls(adapter, 1);

        assertEquals(2, adapter.requests.get(0).size());
        assertEquals("three", adapter.requests.get(0).get(0).getContent());
        assertEquals("four", adapter.requests.get(0).get(1).getContent());
    }

    @Test
    void recordsDetailedSwitchWhenSecondModelProducesFirstData() {
        RecordingAdapter adapter = new RecordingAdapter();
        adapter.firstDeltaCall = 2;
        SwitchRecorder recorder = mock(SwitchRecorder.class);
        orchestrator(adapter, recorder).execute(request(), List.of(model("a"), model("b")),
                "s-1", "text", false, 0L, null, "key-1", "user-1");
        awaitCalls(adapter, 2);

        ArgumentCaptor<SwitchRecord> captor = ArgumentCaptor.forClass(SwitchRecord.class);
        verify(recorder, timeout(2_000)).record(captor.capture());
        SwitchRecord record = captor.getValue();
        assertEquals("s-1", record.sessionId());
        assertEquals("a", record.fromModel());
        assertEquals("b", record.toModel());
        assertEquals("upstream_failure", record.reason());
        assertEquals("upstream_error", record.errorType());
        assertEquals(502, record.upstreamStatus());
        assertEquals("上游未返回有效流式数据", record.errorMessage());
        assertEquals("key-1", record.apiKeyId());
        assertEquals("user-1", record.userId());
        assertEquals(0, record.retryCount());
    }

    @Test
    void recordsRateLimitReasonBackoffAndCallerForStream() {
        RecordingAdapter adapter = new RecordingAdapter();
        adapter.firstDeltaCall = 3;
        adapter.failingModelId = "a";
        adapter.failure = ApiException.rateLimited("stream limited", 5L);
        SwitchRecorder recorder = mock(SwitchRecorder.class);
        StreamModelSwitchOrchestrator orchestrator = new StreamModelSwitchOrchestrator(
                adapter, mock(ModelRegistry.class), new RelayMetrics(new SimpleMeterRegistry()),
                recorder, new ObjectMapper());
        orchestrator.execute(request(), List.of(model("a"), model("b")),
                "s-rate", "text", false, 0L, null, "key-2", "user-2");
        awaitCalls(adapter, 3);

        ArgumentCaptor<SwitchRecord> captor = ArgumentCaptor.forClass(SwitchRecord.class);
        verify(recorder, timeout(2_000)).record(captor.capture());
        SwitchRecord record = captor.getValue();
        assertEquals("rate_limit", record.reason());
        assertEquals(429, record.upstreamStatus());
        assertEquals("rate_limited", record.errorType());
        assertEquals("stream limited", record.errorMessage());
        assertEquals(5L, record.backoffMillis());
        assertEquals(1, record.retryCount());
        assertEquals("key-2", record.apiKeyId());
        assertEquals("user-2", record.userId());
    }

    @Test
    void reportsStreamingUsageOnlyOnceEvenWhenRepeatedInChunks() {
        UsageRepeatingAdapter adapter = new UsageRepeatingAdapter();
        StreamModelSwitchOrchestrator.RelayStreamListener listener =
                mock(StreamModelSwitchOrchestrator.RelayStreamListener.class);
        when(listener.recordUsage(anyString(), any(StreamChunk.Usage.class)))
                .thenReturn(new StreamModelSwitchOrchestrator.QuotaSnapshot(15, 1_000));

        new StreamModelSwitchOrchestrator(adapter, new ModelRegistry(null),
                new RelayMetrics(new SimpleMeterRegistry()), new SwitchRecorder(null), new ObjectMapper())
                .execute(request(), List.of(model("a")), "s-usage", "text",
                        false, 0L, listener, "key-1", "user-1");

        verify(listener, timeout(2_000).times(1))
                .recordUsage(eq("a"), any(StreamChunk.Usage.class));
    }

    private StreamModelSwitchOrchestrator orchestrator(RecordingAdapter adapter) {
        return orchestrator(adapter, new SwitchRecorder(null));
    }

    private StreamModelSwitchOrchestrator orchestrator(RecordingAdapter adapter, SwitchRecorder recorder) {
        return new StreamModelSwitchOrchestrator(adapter, new ModelRegistry(null),
                new RelayMetrics(new SimpleMeterRegistry()), recorder, new ObjectMapper());
    }

    private void awaitCalls(RecordingAdapter adapter, int expected) {
        long deadline = System.currentTimeMillis() + 2_000L;
        while (adapter.streamCalls.get() < expected && System.currentTimeMillis() < deadline) {
            sleep(20L);
        }
        assertEquals(expected, adapter.streamCalls.get());
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private ChatRequest request() {
        return ChatRequest.builder()
                .messages(List.of(Message.builder().role("user").content("hello").build()))
                .stream(true)
                .build();
    }

    private ModelInfo model(String id) {
        return ModelInfo.builder().id(id).modality("text").enabled(true).healthScore(100D).build();
    }

    private static final class RecordingAdapter implements ProviderAdapter {
        private final AtomicInteger streamCalls = new AtomicInteger();
        private final List<List<Message>> requests = new ArrayList<>();
        private int firstDeltaCall;
        private String failingModelId;
        private ApiException failure;

        @Override
        public com.openrouter.relay.model.ChatResponse chat(ModelInfo model, ChatRequest request) {
            return null;
        }

        @Override
        public SseEmitter stream(ModelInfo model, ChatRequest request,
                                 StreamModelSwitchOrchestrator.UpstreamEventListener listener) {
            int call = streamCalls.incrementAndGet();
            requests.add(new ArrayList<>(request.getMessages()));
            if (model.getId().equals(failingModelId) && failure != null) {
                throw failure;
            }
            if (firstDeltaCall > 0 && call == firstDeltaCall) {
                try {
                    listener.onRawData("{\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}");
                } catch (Exception ignored) {
                }
            }
            return listener.emitter();
        }

        @Override
        public List<ModelInfo> listModels() {
            return List.of();
        }

        @Override
        public boolean probe(ModelInfo model) {
            return true;
        }
    }

    private static final class UsageRepeatingAdapter implements ProviderAdapter {
        @Override
        public com.openrouter.relay.model.ChatResponse chat(ModelInfo model, ChatRequest request) {
            return null;
        }

        @Override
        public SseEmitter stream(ModelInfo model, ChatRequest request,
                                 StreamModelSwitchOrchestrator.UpstreamEventListener listener) {
            try {
                String chunk = "{\"model\":\"a\",\"choices\":[{\"delta\":{\"content\":\"ok\"}}],"
                        + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15}}";
                listener.onRawData(chunk);
                listener.onRawData(chunk);
                listener.complete();
            } catch (Exception ignored) {
            }
            return listener.emitter();
        }

        @Override
        public List<ModelInfo> listModels() {
            return List.of();
        }

        @Override
        public boolean probe(ModelInfo model) {
            return true;
        }
    }
}
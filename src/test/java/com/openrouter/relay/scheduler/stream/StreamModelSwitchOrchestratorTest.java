package com.openrouter.relay.scheduler.stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ContextTrimmer;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.scheduler.fallback.SwitchRecorder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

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
    void recordsSwitchWhenSecondModelProducesFirstData() {
        RecordingAdapter adapter = new RecordingAdapter();
        adapter.firstDeltaCall = 2;
        SwitchRecorder recorder = mock(SwitchRecorder.class);
        orchestrator(adapter, recorder).execute(request(), List.of(model("a"), model("b")),
                "s-1", "text", false, 0L, null);
        awaitCalls(adapter, 2);
        verify(recorder, timeout(2_000)).record(eq("s-1"), eq("a"), eq("b"), eq("upstream_failure"));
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

        @Override
        public com.openrouter.relay.model.ChatResponse chat(ModelInfo model, ChatRequest request) {
            return null;
        }

        @Override
        public SseEmitter stream(ModelInfo model, ChatRequest request,
                                 StreamModelSwitchOrchestrator.UpstreamEventListener listener) {
            streamCalls.incrementAndGet();
            requests.add(new ArrayList<>(request.getMessages()));
            if (firstDeltaCall > 0 && streamCalls.get() == firstDeltaCall) {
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
}

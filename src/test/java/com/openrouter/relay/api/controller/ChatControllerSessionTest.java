package com.openrouter.relay.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.adapter.stream.StreamChunk;
import com.openrouter.relay.calibration.CalibrationExperimentAssigner;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.Choice;
import com.openrouter.relay.model.ContextTrimmer;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.model.XRelay;
import com.openrouter.relay.quota.ledger.PerApiKeyQuotaLedger;
import com.openrouter.relay.router.ModelRouter;
import com.openrouter.relay.scheduler.ModelScheduler;
import com.openrouter.relay.scheduler.UpstreamRequestGate;
import com.openrouter.relay.scheduler.fallback.ModelSwitchOrchestrator;
import com.openrouter.relay.scheduler.fallback.SwitchRecordRepository;
import com.openrouter.relay.scheduler.fallback.SwitchRecorder;
import com.openrouter.relay.scheduler.strategy.QuotaHealthSchedulerStrategy;
import com.openrouter.relay.scheduler.strategy.RequestType;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator;
import com.openrouter.relay.session.SessionConversationManager;
import com.openrouter.relay.session.SessionStore;
import com.openrouter.relay.session.store.InMemorySessionStore;
import com.openrouter.relay.traffic.ModelTrafficRecorder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatControllerSessionTest {

    @Test
    void keepsRequestedSessionForSpecificModel() {
        ModelRouter router = mock(ModelRouter.class);
        ModelRegistry registry = mock(ModelRegistry.class);
        ProviderAdapter providerAdapter = mock(ProviderAdapter.class);
        SessionStore sessionStore = new InMemorySessionStore();
        UserEntity user = user();
        ApiKeyEntity apiKey = apiKey();
        when(router.route(any())).thenReturn(ModelInfo.builder().id("z-ai/glm-5.3:free").modality("text").build());
        ChatResponse response = response("z-ai/glm-5.3:free", "ok", false);
        when(providerAdapter.chat(any(), any())).thenReturn(response);
        when(registry.listByPool("text")).thenReturn(List.of());
        ChatController controller = controller(router, providerAdapter, sessionStore, registry);

        ChatResponse result = (ChatResponse) controller.completions(
                ChatRequest.builder().model("z-ai/glm-5.3:free")
                        .sessionId("s-existing")
                        .messages(List.of(message("user", "hello")))
                        .build(),
                request(user, apiKey), new MockHttpServletResponse());

        assertThat(result.getXRelay().getSessionId()).isEqualTo("s-existing");
        assertThat(result.getChoices().get(0).getMessage().getModel()).isEqualTo("z-ai/glm-5.3:free");
        assertThat(result.getChoices().get(0).getMessage().getUpstreamModel()).isEqualTo("z-ai/glm-5.3:free");
        assertThat(sessionStore.find("s-existing").orElseThrow().getMessages()).hasSize(2);
        assertThat(sessionStore.find("s-existing").orElseThrow().getMessages().get(1).getModel())
                .isEqualTo("z-ai/glm-5.3:free");
    }

    @Test
    void carriesStoredHistoryAcrossDifferentModelsForNewMessageOnly() {
        ModelRouter router = routingMock();
        ModelRegistry registry = mock(ModelRegistry.class);
        RecordingAdapter adapter = new RecordingAdapter();
        SessionStore sessionStore = new InMemorySessionStore();
        ChatController controller = controller(router, adapter, sessionStore, registry);
        HttpServletRequest httpRequest = request(user(), apiKey());

        controller.completions(ChatRequest.builder().model("model-a").sessionId("s-cross")
                .messages(List.of(message("user", "remember PINE-7391"))).build(),
                httpRequest, new MockHttpServletResponse());
        ChatResponse second = (ChatResponse) controller.completions(
                ChatRequest.builder().model("model-b").sessionId("s-cross")
                        .messages(List.of(message("user", "what is my code"))).build(),
                httpRequest, new MockHttpServletResponse());

        assertThat(adapter.received.get(1)).extracting(Message::getContent)
                .containsExactly("remember PINE-7391", "reply-model-a", "what is my code");
        assertThat(second.getXRelay().getModelUsed()).isEqualTo("model-b");
        assertThat(sessionStore.find("s-cross").orElseThrow().getMessages())
                .extracting(Message::getContent)
                .containsExactly("remember PINE-7391", "reply-model-a", "what is my code", "reply-model-b");
        assertThat(sessionStore.find("s-cross").orElseThrow().getCurrentModel()).isEqualTo("model-b");
        assertThat(sessionStore.find("s-cross").orElseThrow().getMessages().get(3).getModel()).isEqualTo("model-b");
        assertThat(sessionStore.find("s-cross").orElseThrow().getMessages().get(3).getUpstreamModel())
                .isEqualTo("model-b");
    }

    @Test
    void acceptsClientFullHistoryWithoutDuplicatingSessionMessages() {
        ModelRouter router = routingMock();
        ModelRegistry registry = mock(ModelRegistry.class);
        RecordingAdapter adapter = new RecordingAdapter();
        SessionStore sessionStore = new InMemorySessionStore();
        ChatController controller = controller(router, adapter, sessionStore, registry);
        HttpServletRequest httpRequest = request(user(), apiKey());

        controller.completions(ChatRequest.builder().model("model-a").sessionId("s-full")
                .messages(List.of(message("user", "one"))).build(),
                httpRequest, new MockHttpServletResponse());
        controller.completions(ChatRequest.builder().model("model-b").sessionId("s-full")
                .messages(List.of(message("user", "one"), message("assistant", "reply-model-a"),
                        message("user", "two"))).build(),
                httpRequest, new MockHttpServletResponse());

        assertThat(adapter.received.get(1)).extracting(Message::getContent)
                .containsExactly("one", "reply-model-a", "two");
        assertThat(sessionStore.find("s-full").orElseThrow().getMessages())
                .extracting(Message::getContent)
                .containsExactly("one", "reply-model-a", "two", "reply-model-b");
    }

    @Test
    void carriesHistoryAcrossDifferentModelsForStreamingRequests() {
        ModelRouter router = routingMock();
        ModelRegistry registry = mock(ModelRegistry.class);
        RecordingAdapter adapter = new RecordingAdapter();
        SessionStore sessionStore = new InMemorySessionStore();
        ChatController controller = controller(router, adapter, sessionStore, registry);
        HttpServletRequest httpRequest = request(user(), apiKey());

        controller.completions(ChatRequest.builder().model("model-a").sessionId("s-stream")
                .stream(true).messages(List.of(message("user", "stream one"))).build(),
                httpRequest, new MockHttpServletResponse());
        controller.completions(ChatRequest.builder().model("model-b").sessionId("s-stream")
                .stream(true).messages(List.of(message("user", "stream two"))).build(),
                httpRequest, new MockHttpServletResponse());

        assertThat(adapter.received.get(1)).extracting(Message::getContent)
                .containsExactly("stream one", "stream-model-a", "stream two");
        assertThat(sessionStore.find("s-stream").orElseThrow().getMessages())
                .extracting(Message::getContent)
                .containsExactly("stream one", "stream-model-a", "stream two", "stream-model-b");
        assertThat(sessionStore.find("s-stream").orElseThrow().getCurrentModel()).isEqualTo("model-b");
        assertThat(sessionStore.find("s-stream").orElseThrow().getMessages().get(3).getModel()).isEqualTo("model-b");
        assertThat(sessionStore.find("s-stream").orElseThrow().getMessages().get(3).getUpstreamModel())
                .isEqualTo("model-b");
    }

    @Test
    void persistsActualFallbackModelAndAssistantForAutoNonStream() {
        ModelInfo first = ModelInfo.builder().id("first").modality("text").enabled(true)
                .healthScore(100D).priority("0").contextLength(4096L).build();
        ModelInfo second = ModelInfo.builder().id("second").modality("text").enabled(true)
                .healthScore(100D).priority("0").contextLength(4096L).build();
        ModelRegistry registry = mock(ModelRegistry.class);
        when(registry.listByPool("text")).thenReturn(List.of(first, second));
        ProviderAdapter providerAdapter = mock(ProviderAdapter.class);
        when(providerAdapter.chat(eq(first), any())).thenThrow(ApiException.unavailable("first down"));
        when(providerAdapter.chat(eq(second), any())).thenReturn(response("second", "fallback-answer", false));
        SwitchRecordRepository switchRepository = mock(SwitchRecordRepository.class);
        when(switchRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        RelayMetrics metrics = new RelayMetrics(new SimpleMeterRegistry());
        ModelSwitchOrchestrator orchestrator = new ModelSwitchOrchestrator(
                providerAdapter, registry, metrics, new SwitchRecorder(switchRepository), metrics);
        SessionStore sessionStore = new InMemorySessionStore();
        ChatController controller = controller(routingMock(), providerAdapter, sessionStore, registry, orchestrator);

        ChatResponse result = (ChatResponse) controller.completions(
                ChatRequest.builder().model("auto").sessionId("s-fallback")
                        .messages(List.of(message("user", "hello"))).build(),
                request(user(), apiKey()), new MockHttpServletResponse());

        assertThat(result.getXRelay().getSwitched()).isTrue();
        assertThat(result.getXRelay().getModelUsed()).isEqualTo("second");
        assertThat(sessionStore.find("s-fallback").orElseThrow().getCurrentModel()).isEqualTo("second");
        assertThat(sessionStore.find("s-fallback").orElseThrow().getMessages())
                .extracting(Message::getContent).containsExactly("hello", "fallback-answer");
        assertThat(sessionStore.find("s-fallback").orElseThrow().getMessages().get(1).getModel())
                .isEqualTo("second");
        assertThat(sessionStore.find("s-fallback").orElseThrow().getMessages().get(1).getUpstreamModel())
                .isEqualTo("second");
    }

    @Test
    void assignsCalibrationGroupBeforeAutoRoutingAndPreservesItThroughContextTrim() {
        ModelInfo model = ModelInfo.builder().id("model-a").modality("text").enabled(true)
                .healthScore(100D).priority("0").contextLength(4096L).build();
        ModelRegistry registry = mock(ModelRegistry.class);
        when(registry.listByPool("text")).thenReturn(List.of(model));
        ProviderAdapter providerAdapter = mock(ProviderAdapter.class);
        ChatResponse response = response("model-a", "for-experiment", false);
        when(providerAdapter.chat(eq(model), any())).thenReturn(response);
        SwitchRecordRepository switchRepository = mock(SwitchRecordRepository.class);
        when(switchRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        RelayMetrics metrics = new RelayMetrics(new SimpleMeterRegistry());
        ModelSwitchOrchestrator orchestrator = new ModelSwitchOrchestrator(
                providerAdapter, registry, metrics, new SwitchRecorder(switchRepository), metrics,
                new ContextTrimmer(), 40, 10);
        CalibrationExperimentAssigner assigner = mock(CalibrationExperimentAssigner.class);
        when(assigner.assign(eq("k-1"), eq("text"), eq(RequestType.STANDARD)))
                .thenReturn(Optional.of(new CalibrationExperimentAssigner.Assignment(
                        "exp-1", "TREATMENT")));
        SessionStore sessionStore = new InMemorySessionStore();
        ChatController controller = controller(routingMock(), providerAdapter, sessionStore, registry,
                orchestrator, assigner);

        controller.completions(ChatRequest.builder().model("auto").sessionId("s-experiment")
                        .messages(List.of(message("user", "hello"))).build(),
                request(user(), apiKey()), new MockHttpServletResponse());

        ArgumentCaptor<ChatRequest> captured = ArgumentCaptor.forClass(ChatRequest.class);
        verify(providerAdapter).chat(eq(model), captured.capture());
        assertThat(captured.getValue().getCalibrationExperimentId()).isEqualTo("exp-1");
        assertThat(captured.getValue().getCalibrationExperimentVariant()).isEqualTo("TREATMENT");
    }

    @Test
    void recordsSeparateRelayAndUpstreamModelsOnAssistantMessage() {
        ModelRouter router = mock(ModelRouter.class);
        ModelRegistry registry = mock(ModelRegistry.class);
        ProviderAdapter providerAdapter = mock(ProviderAdapter.class);
        SessionStore sessionStore = new InMemorySessionStore();
        when(router.route(any())).thenReturn(ModelInfo.builder().id("relay-alias").modality("text").build());
        ChatResponse response = ChatResponse.builder()
                .id("cmpl-provenance")
                .model("provider-actual")
                .choices(List.of(Choice.builder()
                        .index(0)
                        .message(Message.builder().role("assistant").content("ok").build())
                        .finishReason("stop")
                        .build()))
                .xRelay(XRelay.builder().modelUsed("relay-alias").upstreamModel("provider-actual")
                        .switched(false).build())
                .build();
        when(providerAdapter.chat(any(), any())).thenReturn(response);
        ChatController controller = controller(router, providerAdapter, sessionStore, registry);

        ChatResponse result = (ChatResponse) controller.completions(
                ChatRequest.builder().model("relay-alias").sessionId("s-provenance")
                        .messages(List.of(message("user", "hello"))).build(),
                request(user(), apiKey()), new MockHttpServletResponse());

        assertThat(result.getChoices().get(0).getMessage().getModel()).isEqualTo("relay-alias");
        assertThat(result.getChoices().get(0).getMessage().getUpstreamModel()).isEqualTo("provider-actual");
        Message stored = sessionStore.find("s-provenance").orElseThrow().getMessages().get(1);
        assertThat(stored.getModel()).isEqualTo("relay-alias");
        assertThat(stored.getUpstreamModel()).isEqualTo("provider-actual");
    }

    @Test
    void recordsStreamingTrafficUsageAndEstimatedCostOnce() throws Exception {
        ModelInfo model = ModelInfo.builder().id("model-a").modality("text").enabled(true)
                .healthScore(100D).contextLength(4096L).inputCost(0.001D).outputCost(0.002D).build();
        ModelRouter router = mock(ModelRouter.class);
        when(router.route(any())).thenReturn(model);
        ModelRegistry registry = mock(ModelRegistry.class);
        when(registry.find("model-a")).thenReturn(Optional.of(model));
        ProviderAdapter providerAdapter = mock(ProviderAdapter.class);
        when(providerAdapter.stream(eq(model), any(), any())).thenAnswer(invocation -> {
            StreamModelSwitchOrchestrator.UpstreamEventListener listener = invocation.getArgument(2);
            String usageChunk = "{\"model\":\"model-a\",\"choices\":[{\"delta\":{\"content\":\"ok\"}}],"
                    + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15}}";
            listener.onRawData(usageChunk);
            listener.onRawData(usageChunk);
            listener.complete();
            return listener.emitter();
        });
        ModelTrafficRecorder trafficRecorder = mock(ModelTrafficRecorder.class);
        ChatController controller = controller(router, providerAdapter,
                new InMemorySessionStore(), registry);
        controller.setTrafficRecorder(trafficRecorder);

        controller.completions(ChatRequest.builder().model("model-a").sessionId("s-stream-usage")
                        .stream(true).messages(List.of(message("user", "hello"))).build(),
                request(user(), apiKey()), new MockHttpServletResponse());

        ArgumentCaptor<LocalDateTime> hour = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(trafficRecorder).recordUsage(eq("model-a"), eq("text"), eq("STREAMING"),
                hour.capture(), eq(10L), eq(5L), eq(15L),
                org.mockito.ArgumentMatchers.doubleThat(value -> Math.abs(value - 0.02D) < 1.0E-9D));
        assertThat(hour.getValue().getMinute()).isZero();
        assertThat(hour.getValue().getSecond()).isZero();
    }

    private ModelRouter routingMock() {
        ModelRouter router = mock(ModelRouter.class);
        when(router.route(any())).thenAnswer(invocation -> {
            ChatRequest request = invocation.getArgument(0);
            return ModelInfo.builder().id(request.getModel()).modality("text").enabled(true)
                    .healthScore(100D).contextLength(4096L).build();
        });
        return router;
    }

    private ChatController controller(ModelRouter router, ProviderAdapter providerAdapter,
                                      SessionStore sessionStore, ModelRegistry registry) {
        return controller(router, providerAdapter, sessionStore, registry, mock(ModelSwitchOrchestrator.class));
    }

    private ChatController controller(ModelRouter router, ProviderAdapter providerAdapter,
                                      SessionStore sessionStore, ModelRegistry registry,
                                      ModelSwitchOrchestrator orchestrator) {
        return controller(router, providerAdapter, sessionStore, registry, orchestrator,
                CalibrationExperimentAssigner.NOOP);
    }

    private ChatController controller(ModelRouter router, ProviderAdapter providerAdapter,
                                      SessionStore sessionStore, ModelRegistry registry,
                                      ModelSwitchOrchestrator orchestrator,
                                      CalibrationExperimentAssigner assigner) {
        PerApiKeyQuotaLedger quotaLedger = new PerApiKeyQuotaLedger();
        ModelScheduler scheduler = new ModelScheduler(new QuotaHealthSchedulerStrategy(), registry, quotaLedger);
        RelayMetrics metrics = new RelayMetrics(new SimpleMeterRegistry());
        UpstreamRequestGate gate = new UpstreamRequestGate(2, new SimpleMeterRegistry());
        StreamModelSwitchOrchestrator streamOrchestrator = new StreamModelSwitchOrchestrator(
                providerAdapter, registry, metrics, new SwitchRecorder(null), new ObjectMapper());
        return new ChatController(router, scheduler, registry, providerAdapter, quotaLedger,
                metrics, orchestrator, streamOrchestrator, gate,
                new SessionConversationManager(sessionStore), assigner);
    }

    private ChatResponse response(String modelId, String content, boolean switched) {
        return ChatResponse.builder()
                .id("cmpl-test")
                .model(modelId)
                .choices(List.of(Choice.builder()
                        .index(0)
                        .message(Message.builder().role("assistant").content(content).build())
                        .finishReason("stop")
                        .build()))
                .xRelay(XRelay.builder().modelUsed(modelId).upstreamModel(modelId).switched(switched).build())
                .build();
    }

    private Message message(String role, String content) {
        return Message.builder().role(role).content(content).build();
    }

    private UserEntity user() {
        UserEntity user = new UserEntity();
        user.setId("u-1");
        user.setUsername("test-user");
        return user;
    }

    private ApiKeyEntity apiKey() {
        ApiKeyEntity apiKey = new ApiKeyEntity();
        apiKey.setId("k-1");
        apiKey.setUserId("u-1");
        return apiKey;
    }

    private HttpServletRequest request(UserEntity user, ApiKeyEntity apiKey) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("relay.user")).thenReturn(user);
        when(request.getAttribute("relay.apiKey")).thenReturn(apiKey);
        return request;
    }

    private static final class RecordingAdapter implements ProviderAdapter {
        private final List<List<Message>> received = new ArrayList<>();

        @Override
        public ChatResponse chat(ModelInfo model, ChatRequest request) {
            received.add(new ArrayList<>(request.getMessages()));
            return ChatResponse.builder()
                    .id("cmpl-" + model.getId())
                    .model(model.getId())
                    .choices(List.of(Choice.builder()
                            .index(0)
                            .message(Message.builder().role("assistant")
                                    .content("reply-" + model.getId()).build())
                            .finishReason("stop")
                            .build()))
                    .xRelay(XRelay.builder().modelUsed(model.getId())
                            .upstreamModel(model.getId()).switched(false).build())
                    .build();
        }

        @Override
        public SseEmitter stream(ModelInfo model, ChatRequest request,
                                 StreamModelSwitchOrchestrator.UpstreamEventListener listener) {
            received.add(new ArrayList<>(request.getMessages()));
            try {
                listener.onRawData("{\"model\":\"" + model.getId()
                        + "\",\"choices\":[{\"delta\":{\"content\":\"stream-" + model.getId() + "\"}}]}");
                listener.complete();
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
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

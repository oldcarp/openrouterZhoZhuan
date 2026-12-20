package com.openrouter.relay.api.controller;

import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.model.XRelay;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.quota.ledger.PerApiKeyQuotaLedger;
import com.openrouter.relay.router.ModelRouter;
import com.openrouter.relay.scheduler.ModelScheduler;
import com.openrouter.relay.scheduler.UpstreamRequestGate;
import com.openrouter.relay.scheduler.strategy.QuotaHealthSchedulerStrategy;
import com.openrouter.relay.scheduler.fallback.ModelSwitchOrchestrator;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.session.SessionStore;
import com.openrouter.relay.session.store.InMemorySessionStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChatControllerSessionTest {

    @Test
    void keepsRequestedSessionForSpecificModel() throws Exception {
        ModelRouter router = mock(ModelRouter.class);
        ModelRegistry registry = mock(ModelRegistry.class);
        ProviderAdapter providerAdapter = mock(ProviderAdapter.class);
        SessionStore sessionStore = new InMemorySessionStore();
        UserEntity user = user();
        ApiKeyEntity apiKey = apiKey();
        when(router.route(any())).thenReturn(ModelInfo.builder().id("z-ai/glm-5.3:free").modality("text").build());
        ChatResponse response = ChatResponse.builder().model("z-ai/glm-5.3:free").xRelay(new XRelay()).build();
        when(providerAdapter.chat(any(), any())).thenReturn(response);
        when(registry.listByPool("text")).thenReturn(List.of());
        ChatController controller = controller(router, providerAdapter, sessionStore, registry);

        HttpServletRequest httpRequest = request(user, apiKey);
        ChatRequest chatRequest = ChatRequest.builder().model("z-ai/glm-5.3:free")
                .sessionId("s-existing")
                .messages(List.of(message()))
                .build();

        ChatResponse result = (ChatResponse) controller.completions(chatRequest, httpRequest, new org.springframework.mock.web.MockHttpServletResponse());

        assertThat(result.getXRelay().getSessionId()).isEqualTo("s-existing");
    }

    private ChatController controller(ModelRouter router, ProviderAdapter providerAdapter,
                                      SessionStore sessionStore, ModelRegistry registry) {
        ModelScheduler scheduler = new ModelScheduler(new QuotaHealthSchedulerStrategy(), registry, new PerApiKeyQuotaLedger());
        ModelSwitchOrchestrator orchestrator = mock(ModelSwitchOrchestrator.class);
        RelayMetrics metrics = new RelayMetrics(new SimpleMeterRegistry());
        UpstreamRequestGate gate = new UpstreamRequestGate(2, new SimpleMeterRegistry());
        return new ChatController(router, scheduler, registry, providerAdapter, sessionStore, new PerApiKeyQuotaLedger(), metrics, orchestrator, new StreamModelSwitchOrchestrator(providerAdapter, registry, metrics, null, new ObjectMapper()), gate);
    }

    private com.openrouter.relay.model.Message message() {
        return com.openrouter.relay.model.Message.builder().role("user").content("hello").build();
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
}
package com.openrouter.relay.router;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.router.strategy.AutoModelRouterStrategy;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModelRouterTest {

    private final ModelRegistry registry = mock(ModelRegistry.class);
    private final ModelRouter router = new ModelRouter(new AutoModelRouterStrategy(), registry);

    @Test
    void rejectsExplicitModelUnavailableInChina() {
        ModelInfo unavailable = ModelInfo.builder()
                .id("vendor/blocked:free")
                .enabled(true)
                .chinaAvailable(false)
                .build();
        when(registry.find("vendor/blocked:free")).thenReturn(Optional.of(unavailable));

        assertThatThrownBy(() -> router.route(ChatRequest.builder().model("vendor/blocked:free").build()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("未启用");
    }

    @Test
    void routesExplicitAvailableModel() {
        ModelInfo available = ModelInfo.builder()
                .id("z-ai/available:free")
                .enabled(true)
                .chinaAvailable(true)
                .build();
        when(registry.find("z-ai/available:free")).thenReturn(Optional.of(available));

        assertThat(router.route(ChatRequest.builder().model("z-ai/available:free").build()))
                .isSameAs(available);
    }
}

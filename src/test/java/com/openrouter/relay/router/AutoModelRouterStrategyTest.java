package com.openrouter.relay.router;

import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.Function;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.Tool;
import com.openrouter.relay.router.strategy.AutoModelRouterStrategy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AutoModelRouterStrategyTest {

    private final AutoModelRouterStrategy strategy = new AutoModelRouterStrategy();

    @Test
    void selectsChinesePrimaryTextModelForAutoTextRequest() {
        ModelInfo primary = model("z-ai/glm-5.3:free", "text", true, true, true, 0);
        ModelInfo fallback = model("nemotron/nemotron-3-ultra:free", "text", false, true, true, 1);
        ChatRequest request = ChatRequest.builder()
                .model("auto")
                .modality("auto")
                .messages(List.of(Message.builder().role("user").content("hello").build()))
                .build();

        ModelInfo selected = strategy.select(request, List.of(fallback, primary));

        assertThat(selected.getId()).isEqualTo("z-ai/glm-5.3:free");
    }

    @Test
    void selectsVisionModelForVisionRequest() {
        ModelInfo text = model("z-ai/glm-5.3:free", "text", true, true, true, 0);
        ModelInfo vision = model("nvidia/nemotron-3.5-super-vl:free", "vision", true, false, false, 0);
        ChatRequest request = ChatRequest.builder()
                .model("auto")
                .modality("vision")
                .messages(List.of(Message.builder().role("user").content("look").build()))
                .build();

        ModelInfo selected = strategy.select(request, List.of(text, vision));

        assertThat(selected.getId()).isEqualTo("nvidia/nemotron-3.5-super-vl:free");
    }

    @Test
    void rejectsModelWithoutRequiredToolCapability() {
        ModelInfo withoutTools = model("z-ai/glm-5.3:free", "text", true, true, false, 0);
        ModelInfo withTools = model("scaledown/toolcall:free", "text", true, false, true, 1);
        ChatRequest request = ChatRequest.builder()
                .model("auto")
                .modality("text")
                .messages(List.of(Message.builder().role("user").content("call tool").build()))
                .tools(List.of(Tool.builder().type("function").function(new Function()).build()))
                .build();

        ModelInfo selected = strategy.select(request, List.of(withoutTools, withTools));

        assertThat(selected.getId()).isEqualTo("scaledown/toolcall:free");
    }

    @Test
    void rejectsModelWithoutRequiredReasoningCapability() {
        ModelInfo withoutReasoning = model("recursive/flint-v1.1:free", "text", true, false, true, 0);
        ModelInfo withReasoning = model("z-ai/glm-5.3:free", "text", true, true, true, 1);
        ChatRequest request = ChatRequest.builder()
                .model("auto")
                .modality("text")
                .messages(List.of(Message.builder().role("user").content("reason").build()))
                .metadata(Map.of("reasoning", true))
                .build();

        ModelInfo selected = strategy.select(request, List.of(withoutReasoning, withReasoning));

        assertThat(selected.getId()).isEqualTo("z-ai/glm-5.3:free");
    }

    private ModelInfo model(String id, String modality, boolean chinaAvailable, boolean reasoning, boolean tools, int priority) {
        return ModelInfo.builder()
                .id(id)
                .modality(modality)
                .chinaAvailable(chinaAvailable)
                .reasoning(reasoning)
                .tools(tools)
                .enabled(true)
                .priority(String.valueOf(priority))
                .healthScore(100.0D)
                .build();
    }
}

package com.openrouter.relay.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MessageModelProvenanceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serializesAndDeserializesAssistantModelProvenance() throws Exception {
        String json = "{\"role\":\"assistant\",\"content\":\"ok\","
                + "\"model\":\"~z-ai/glm-latest:free\","
                + "\"upstream_model\":\"z-ai/glm-5.3:free\"}";

        Message message = objectMapper.readValue(json, Message.class);
        String serialized = objectMapper.writeValueAsString(message);

        assertThat(message.getRole()).isEqualTo("assistant");
        assertThat(message.getContent()).isEqualTo("ok");
        assertThat(message.getModel()).isEqualTo("~z-ai/glm-latest:free");
        assertThat(message.getUpstreamModel()).isEqualTo("z-ai/glm-5.3:free");
        assertThat(serialized).contains("\"model\":\"~z-ai/glm-latest:free\"");
        assertThat(serialized).contains("\"upstream_model\":\"z-ai/glm-5.3:free\"");
    }

    @Test
    void equalityIgnoresModelProvenanceForHistoryDeduplication() {
        Message stored = Message.builder().role("assistant").content("answer")
                .model("relay-model").upstreamModel("provider-model").build();
        Message client = Message.builder().role("assistant").content("answer").build();

        assertThat(stored).isEqualTo(client);
        assertThat(stored.hashCode()).isEqualTo(client.hashCode());
    }
}
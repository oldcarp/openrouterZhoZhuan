package com.openrouter.relay.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class XRelaySerializationTest {

    @Test
    void serializesModelUsedWithContractName() throws Exception {
        XRelay relay = XRelay.builder().sessionId("s-1").modelPool("text").modelUsed("z-ai/glm-5.3:free")
                .upstreamModel("~z-ai/glm-latest:free")
                .switched(false).quotaUsed(10).quotaLimit(1000).build();

        String json = new ObjectMapper().writeValueAsString(relay);

        assertThat(json).contains("\"model_used\":\"z-ai/glm-5.3:free\"");
        assertThat(json).contains("\"upstream_model\":\"~z-ai/glm-latest:free\"");
        assertThat(json).contains("\"switched\":false");
        assertThat(json).contains("\"quota_used\":10");
        assertThat(json).contains("\"quota_limit\":1000");
    }
}
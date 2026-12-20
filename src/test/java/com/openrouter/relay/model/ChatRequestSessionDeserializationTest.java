package com.openrouter.relay.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChatRequestSessionDeserializationTest {

    @Test
    void readsSessionIdFromSessionIdField() throws Exception {
        String json = "{\"model\":\"auto\",\"session_id\":\"s-existing\",\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}";

        ChatRequest request = new ObjectMapper().readValue(json, ChatRequest.class);

        assertThat(request.getSessionId()).isEqualTo("s-existing");
        assertThat(request.getMessages()).hasSize(1);
    }

    @Test
    void keepsCalibrationAssignmentInternalToRelay() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ChatRequest request = ChatRequest.builder()
                .model("auto")
                .calibrationExperimentId("exp-1")
                .calibrationExperimentVariant("TREATMENT")
                .build();

        String json = mapper.writeValueAsString(request);

        assertThat(json).doesNotContain("calibrationExperiment");
        ChatRequest parsed = mapper.readValue(
                "{\"model\":\"auto\",\"calibrationExperimentId\":\"client\",\"messages\":[]}",
                ChatRequest.class);
        assertThat(parsed.getCalibrationExperimentId()).isNull();
    }
}
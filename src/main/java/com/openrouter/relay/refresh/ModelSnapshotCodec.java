package com.openrouter.relay.refresh;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelSnapshot;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

final class ModelSnapshotCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    private ModelSnapshotCodec() {
    }

    static String toJson(ModelSnapshot snapshot) throws IOException {
        return MAPPER.createObjectNode()
                .put("fetched_date", snapshot.fetchedDate().toString())
                .put("fetched_at", snapshot.fetchedAt().toString())
                .set("models", MAPPER.valueToTree(snapshot.models()))
                .toString();
    }

    static ModelSnapshot fromJson(String json) throws IOException {
        var root = MAPPER.readTree(json);
        List<ModelInfo> models = MAPPER.convertValue(
                root.path("models"),
                new TypeReference<List<ModelInfo>>() { });
        return new ModelSnapshot(
                LocalDate.parse(root.path("fetched_date").asText()),
                LocalDateTime.parse(root.path("fetched_at").asText()),
                models);
    }
}
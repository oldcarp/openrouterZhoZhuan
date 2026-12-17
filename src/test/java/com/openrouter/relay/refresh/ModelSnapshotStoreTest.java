package com.openrouter.relay.refresh;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ModelSnapshotStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void restoresSnapshotFromDiskWhenMemoryCacheIsEmpty() {
        Path path = tempDir.resolve("snapshot.json");
        ModelSnapshot saved = new ModelSnapshot(LocalDate.now(), LocalDateTime.now(),
                List.of(model("z-ai/glm-5.3:free", "text", true)));
        new ModelSnapshotStore(path).save(saved);

        ModelSnapshot restored = new ModelSnapshotStore(path).current().orElseThrow();

        assertThat(restored.models()).extracting(ModelInfo::getId)
                .containsExactly("z-ai/glm-5.3:free");
        assertThat(restored.models().get(0).getReasoning()).isTrue();
    }

    private ModelInfo model(String id, String modality, boolean reasoning) {
        return ModelInfo.builder()
                .id(id)
                .modality(modality)
                .reasoning(reasoning)
                .tools(true)
                .enabled(true)
                .priority("0")
                .healthScore(100.0D)
                .chinaAvailable(id.startsWith("z-ai"))
                .inputModalities(List.of(modality))
                .supportedParameters(List.of("reasoning", "tools"))
                .build();
    }
}

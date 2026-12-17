package com.openrouter.relay;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.ModelRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = RelayApplication.class, properties = {
    "spring.datasource.url=jdbc:sqlite:target/test-relay.db",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
class RelayApplicationTests {

    @Autowired
    private ModelRegistry modelRegistry;

    @Autowired
    private ModelRepository modelRepository;

    @Test
    void contextLoadsAndModelRegistrySeedsDefaults() {
        assertThat(modelRepository.count()).isGreaterThanOrEqualTo(6);
        List<ModelInfo> models = modelRegistry.listEnabled();
        assertThat(models).extracting(ModelInfo::getId)
                .contains("z-ai/glm-5.3:free", "nvidia/nemotron-3.5-super-vl:free");
    }
}

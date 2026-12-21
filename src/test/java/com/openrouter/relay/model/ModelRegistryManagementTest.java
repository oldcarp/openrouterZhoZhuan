package com.openrouter.relay.model;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModelRegistryManagementTest {

    private final ModelRepository repository = mock(ModelRepository.class);
    private final ModelRegistry registry = new ModelRegistry(repository);

    @Test
    void updatesEnabledFlagAndPriorityWithClamping() {
        EntityModel entity = entity("model-a", "1", true);
        when(repository.findById("model-a")).thenReturn(Optional.of(entity));
        when(repository.save(any(EntityModel.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ModelInfo disabled = registry.updateEnabled("model-a", false).orElseThrow();
        ModelInfo downgraded = registry.updatePriority("model-a", 150).orElseThrow();
        ModelInfo promoted = registry.updatePriority("model-a", -5).orElseThrow();

        assertThat(disabled.isEnabled()).isFalse();
        assertThat(downgraded.getPriority()).isEqualTo("99");
        assertThat(promoted.getPriority()).isEqualTo("0");
    }

    @Test
    void listEnabledExcludesModelsUnavailableInChina() {
        EntityModel available = entity("available", "0", true);
        available.setChinaAvailable(true);
        EntityModel unavailable = entity("unavailable", "0", true);
        unavailable.setChinaAvailable(false);
        when(repository.findByEnabledTrueOrderByPriorityAsc()).thenReturn(List.of(unavailable, available));

        assertThat(registry.listEnabled()).extracting(ModelInfo::getId).containsExactly("available");
        assertThat(registry.listByPool("text")).extracting(ModelInfo::getId).containsExactly("available");
    }

    @Test
    void listsAllModelsIncludingDisabledSortedByPriority() {
        EntityModel disabled = entity("disabled", "9", false);
        EntityModel primary = entity("primary", "0", true);
        when(repository.findAll()).thenReturn(List.of(disabled, primary));

        List<ModelInfo> models = registry.listAll();

        assertThat(models).extracting(ModelInfo::getId).containsExactly("primary", "disabled");
        assertThat(models.get(1).isEnabled()).isFalse();
    }

    private EntityModel entity(String id, String priority, boolean enabled) {
        EntityModel entity = new EntityModel();
        entity.setId(id);
        entity.setName(id);
        entity.setModality("text");
        entity.setPriority(priority);
        entity.setEnabled(enabled);
        entity.setHealthScore(100.0D);
        entity.setUpdatedAt(LocalDateTime.now());
        return entity;
    }
}
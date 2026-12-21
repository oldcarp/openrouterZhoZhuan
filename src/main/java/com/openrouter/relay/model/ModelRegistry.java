package com.openrouter.relay.model;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class ModelRegistry {

    private final ModelRepository modelRepository;

    @PostConstruct
    public void seedDefaultModels() {
        if (modelRepository.count() > 0) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        DefaultModelCatalog.models().forEach(model -> save(toEntity(model, now)));
    }

    public List<ModelInfo> listEnabled() {
        return modelRepository.findByEnabledTrueOrderByPriorityAsc().stream()
                .filter(EntityModel::isChinaAvailable)
                .map(this::toModelInfo)
                .sorted(Comparator.comparingInt(info -> parsePriority(info.getPriority())))
                .toList();
    }

    public List<ModelInfo> listAll() {
        return modelRepository.findAll().stream()
                .map(this::toModelInfo)
                .sorted(Comparator.comparingInt(info -> parsePriority(info.getPriority())))
                .toList();
    }

    public List<ModelInfo> listByPool(String pool) {
        return listEnabled().stream()
                .filter(model -> pool.equalsIgnoreCase(model.getModality()))
                .toList();
    }

    public Optional<ModelInfo> find(String id) {
        return modelRepository.findById(id).map(this::toModelInfo);
    }

    public void updateHealth(String id, double healthScore) {
        modelRepository.findById(id).ifPresent(model -> {
            model.setHealthScore(healthScore);
            model.setUpdatedAt(LocalDateTime.now());
            modelRepository.save(model);
        });
    }

    public void updateRateLimit(String id, LocalDateTime rateLimitedUntil) {
        modelRepository.findById(id).ifPresent(model -> {
            model.setRateLimitedUntil(rateLimitedUntil);
            model.setRateLimitCount((model.getRateLimitCount() == null ? 0 : model.getRateLimitCount()) + 1);
            model.setUpdatedAt(LocalDateTime.now());
            modelRepository.save(model);
        });
    }

    public void clearRateLimit(String id) {
        modelRepository.findById(id).ifPresent(model -> {
            model.setRateLimitedUntil(null);
            modelRepository.save(model);
        });
    }

    public Optional<ModelInfo> updateEnabled(String id, boolean enabled) {
        return modelRepository.findById(id).map(model -> {
            model.setEnabled(enabled);
            model.setUpdatedAt(LocalDateTime.now());
            return toModelInfo(modelRepository.save(model));
        });
    }

    public Optional<ModelInfo> updatePriority(String id, int priority) {
        int normalized = Math.max(0, Math.min(99, priority));
        return modelRepository.findById(id).map(model -> {
            model.setPriority(String.valueOf(normalized));
            model.setUpdatedAt(LocalDateTime.now());
            return toModelInfo(modelRepository.save(model));
        });
    }

    public void replaceAll(List<ModelInfo> models) {
        List<EntityModel> existing = modelRepository.findAll();
        modelRepository.deleteAll();
        LocalDateTime now = LocalDateTime.now();
        for (ModelInfo model : models) {
            EntityModel previous = existing.stream()
                    .filter(item -> item.getId().equals(model.getId()))
                    .findFirst()
                    .orElse(null);
            save(toEntity(model, now, previous));
        }
    }

    private ModelInfo toModelInfo(EntityModel entity) {
        return ModelInfo.builder()
                .id(entity.getId())
                .name(entity.getName())
                .contextLength(entity.getContextLength())
                .inputCost(entity.getInputCost())
                .outputCost(entity.getOutputCost())
                .reasoning(entity.isReasoning())
                .tools(entity.isTools())
                .modality(entity.getModality())
                .category(entity.getCategory())
                .description(entity.getDescription())
                .inputModalities(splitList(entity.getInputModalities()))
                .supportedParameters(splitList(entity.getSupportedParameters()))
                .enabled(entity.isEnabled())
                .priority(entity.getPriority())
                .tier(parseTier(entity.getTier()))
                .healthScore(entity.getHealthScore())
                .chinaAvailable(entity.isChinaAvailable())
                .updatedAt(entity.getUpdatedAt())
                .rateLimitedUntil(entity.getRateLimitedUntil())
                .rateLimitCount(entity.getRateLimitCount())
                .build();
    }

    private EntityModel toEntity(ModelInfo model, LocalDateTime now) {
        return toEntity(model, now, null);
    }

    private EntityModel toEntity(ModelInfo model, LocalDateTime now, EntityModel previous) {
        EntityModel entity = new EntityModel();
        entity.setId(model.getId());
        entity.setName(model.getName());
        entity.setContextLength(model.getContextLength());
        entity.setInputCost(model.getInputCost() != null ? model.getInputCost()
                : previous == null ? 0.0D : previous.getInputCost());
        entity.setOutputCost(model.getOutputCost() != null ? model.getOutputCost()
                : previous == null ? 0.0D : previous.getOutputCost());
        entity.setReasoning(Boolean.TRUE.equals(model.getReasoning()));
        entity.setTools(Boolean.TRUE.equals(model.getTools()));
        entity.setModality(model.getModality());
        entity.setCategory(model.getCategory());
        entity.setDescription(model.getDescription());
        entity.setInputModalities(String.join(",", model.getInputModalities()));
        entity.setSupportedParameters(String.join(",", model.getSupportedParameters()));
        entity.setEnabled(model.isEnabled());
        entity.setPriority(model.getPriority());
        entity.setTier(model.getTier() == null ? null : model.getTier().name());
        entity.setChinaAvailable(Boolean.TRUE.equals(model.getChinaAvailable()));
        entity.setHealthScore(model.getHealthScore() == null ? 100.0D : model.getHealthScore());
        entity.setUpdatedAt(now);
        if (previous != null) {
            entity.setRateLimitedUntil(previous.getRateLimitedUntil());
            entity.setRateLimitCount(previous.getRateLimitCount());
        }
        return entity;
    }

    private void save(EntityModel entity) {
        modelRepository.save(entity);
    }

    private List<String> splitList(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return List.of(value.split(","));
    }

    private int parsePriority(String priority) {
        try {
            return Integer.parseInt(priority == null ? "99" : priority);
        } catch (NumberFormatException exception) {
            return 99;
        }
    }

    private ModelTier parseTier(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return ModelTier.valueOf(value);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }
}
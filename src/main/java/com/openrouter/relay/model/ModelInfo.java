package com.openrouter.relay.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ModelInfo {
    private String id;
    private String name;
    private Long contextLength;
    private Double inputCost;
    private Double outputCost;
    private Boolean reasoning;
    private Boolean tools;
    private String modality;
    private Boolean chinaAvailable;
    private String category;
    private String description;
    private List<String> inputModalities;
    private List<String> supportedParameters;
    private boolean enabled;
    private String priority;
    private ModelTier tier;
    private Double healthScore;
    private LocalDateTime updatedAt;
    private LocalDateTime rateLimitedUntil;
    private Integer rateLimitCount;
}

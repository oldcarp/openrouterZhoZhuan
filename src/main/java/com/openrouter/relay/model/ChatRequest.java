package com.openrouter.relay.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class ChatRequest {
    private String model;
    private List<Message> messages;
    @JsonProperty("session_id")
    private String sessionId;
    private String modality;
    @JsonProperty("max_tokens")
    private Integer maxTokens;
    private Integer priority;
    private Double weight;
    private Double temperature;
    private List<Tool> tools;
    private Boolean stream;
    private Map<String, Object> metadata;
    @JsonIgnore
    private String calibrationExperimentId;
    @JsonIgnore
    private String calibrationExperimentVariant;
}

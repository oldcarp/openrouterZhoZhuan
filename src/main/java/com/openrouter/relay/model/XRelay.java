package com.openrouter.relay.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonPropertyOrder({"session_id", "model_pool", "model_used", "upstream_model", "switched", "translated", "quota_used", "quota_limit"})
public class XRelay {
    @JsonProperty("session_id")
    private String sessionId;
    @JsonProperty("model_pool")
    private String modelPool;
    @JsonProperty("model_used")
    private String modelUsed;
    @JsonProperty("upstream_model")
    private String upstreamModel;
    private Boolean switched;
    private Boolean translated;
    @JsonProperty("quota_used")
    private Integer quotaUsed;
    @JsonProperty("quota_limit")
    private Integer quotaLimit;
}
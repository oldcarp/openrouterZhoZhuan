package com.openrouter.relay.adapter.stream;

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
@JsonPropertyOrder({"id", "object", "created", "model", "choices", "usage", "x_relay"})
public class StreamChunk {
    private String id;
    private String object;
    private Long created;
    private String model;
    private Object choices;
    private Usage usage;
    @JsonProperty("x_relay")
    private XRelay xRelay;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonPropertyOrder({"prompt_tokens", "completion_tokens", "total_tokens"})
    public static class Usage {
        @JsonProperty("prompt_tokens")
        private Integer promptTokens;
        @JsonProperty("completion_tokens")
        private Integer completionTokens;
        @JsonProperty("total_tokens")
        private Integer totalTokens;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonPropertyOrder({"session_id", "model_pool", "model_used", "upstream_model", "switched", "translated"})
    public static class XRelay {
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
    }
}

package com.openrouter.relay.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Choice {
    private Integer index;
    private Message message;
    @JsonProperty("finish_reason")
    private String finishReason;
}
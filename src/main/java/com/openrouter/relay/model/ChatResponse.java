package com.openrouter.relay.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatResponse {
    private String id;
    private String object;
    private String model;
    private List<Choice> choices;
    private Usage usage;
    @JsonProperty("x_relay")
    private XRelay xRelay;
}
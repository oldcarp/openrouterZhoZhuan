package com.openrouter.relay.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class Message {
    private String role;
    private String content;
    private String name;
    @JsonProperty("content_parts")
    private List<ContentPart> contentParts;
    @JsonProperty("tool_call_id")
    private String toolCallId;
    @JsonProperty("tool_calls")
    private List<ToolCall> toolCalls;
    @JsonProperty("model")
    @EqualsAndHashCode.Exclude
    private String model;
    @JsonProperty("upstream_model")
    @EqualsAndHashCode.Exclude
    private String upstreamModel;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 兼容 content 为字符串或多模态数组：字符串绑定 content，数组绑定 contentParts。
     * 其余字段仍由 Jackson 正常绑定；模型溯源字段不参与历史去重。
     */
    @JsonCreator
    public Message(@JsonProperty("role") String role,
                   @JsonProperty("content") JsonNode content,
                   @JsonProperty("name") String name,
                   @JsonProperty("content_parts") List<ContentPart> contentParts,
                   @JsonProperty("tool_call_id") String toolCallId,
                   @JsonProperty("tool_calls") List<ToolCall> toolCalls,
                   @JsonProperty("model") String model,
                   @JsonProperty("upstream_model") String upstreamModel) {
        this.role = role;
        this.name = name;
        this.contentParts = contentParts;
        this.toolCallId = toolCallId;
        this.toolCalls = toolCalls;
        this.model = model;
        this.upstreamModel = upstreamModel;
        if (content != null && content.isTextual()) {
            this.content = content.asText();
        } else if (content != null && content.isArray()) {
            if (this.contentParts == null) {
                this.contentParts = new ArrayList<>();
            }
            content.forEach(node -> this.contentParts.add(
                    node.isObject() ? MAPPER.convertValue(node, ContentPart.class) : null));
        }
    }
}
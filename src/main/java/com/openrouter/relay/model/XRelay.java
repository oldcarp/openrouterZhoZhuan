package com.openrouter.relay.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class XRelay {
    private String sessionId;
    private String modelPool;
    private Boolean switched;
    private Boolean translated;
    private Integer quotaUsed;
    private Integer quotaLimit;
}

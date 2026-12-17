package com.openrouter.relay.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HealthStatus {
    private String modelId;
    private boolean healthy;
    private Integer consecutiveFailures;
    private Integer successCount;
    private Long lastCheckTime;
    private Long lastSuccessTime;
    private String lastError;
}

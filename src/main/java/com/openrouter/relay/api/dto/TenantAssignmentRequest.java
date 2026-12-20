package com.openrouter.relay.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class TenantAssignmentRequest {
    @NotBlank
    @Size(max = 128)
    @Pattern(regexp = "[A-Za-z0-9._:@-]+")
    private String tenantId;
}
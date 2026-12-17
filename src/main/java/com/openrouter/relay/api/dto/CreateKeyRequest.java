package com.openrouter.relay.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CreateKeyRequest {
    @NotBlank
    @Size(max = 128)
    private String name;
}

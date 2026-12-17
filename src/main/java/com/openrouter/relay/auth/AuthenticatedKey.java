package com.openrouter.relay.auth;

import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class AuthenticatedKey {
    private final ApiKeyEntity key;
    private final UserEntity user;
}

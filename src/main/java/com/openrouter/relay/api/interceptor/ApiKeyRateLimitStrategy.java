package com.openrouter.relay.api.interceptor;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.model.ApiKeyEntity;

public interface ApiKeyRateLimitStrategy {

    void acquireApiKey(ApiKeyEntity apiKey, RelayProperties properties);
}
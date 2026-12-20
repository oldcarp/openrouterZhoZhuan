package com.openrouter.relay.policy;

public interface PolicyResolver {

    EffectivePolicy resolveForApiKey(String apiKeyId);
}
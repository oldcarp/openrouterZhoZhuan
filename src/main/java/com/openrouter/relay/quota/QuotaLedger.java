package com.openrouter.relay.quota;

public interface QuotaLedger {

    boolean hasQuota(String apiKeyId, String modelId, int tokens);

    void record(String apiKeyId, String modelId, int tokens);

    int used(String apiKeyId);

    int used(String apiKeyId, String modelId);

    int limit(String apiKeyId, String modelId);
}

package com.openrouter.relay.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class RelayMetrics {

    private final MeterRegistry registry;

    public RelayMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordEntryRequest() {
        registry.counter("relay.entry.requests").increment();
    }

    public void recordChat(String model, boolean success) {
        registry.counter("relay.chat.requests", "model", model, "result", String.valueOf(success)).increment();
    }

    public void recordUpstreamAttempt(String model, boolean success) {
        registry.counter("relay.upstream.attempts", "model", model,
                "result", String.valueOf(success)).increment();
    }

    public void recordSwitch(String from, String to) {
        registry.counter("relay.model.switches", "from", from, "to", to).increment();
    }

    public void recordRateLimit() {
        registry.counter("relay.rate.limited").increment();
    }

    public void recordRateLimitCooldown(String model) {
        registry.counter("relay.model.rate_limit_cooldown", "model", model).increment();
    }

    public void recordSwitchReason(String reason) {
        registry.counter("relay.model.switch_reason", "reason", reason).increment();
    }

    public void recordUpstreamBackoff(String model) {
        registry.counter("relay.upstream.backoff", "model", model).increment();
    }

    public MeterRegistry registry() {
        return registry;
    }
}
package com.openrouter.relay.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class RelayMetrics {

    private final MeterRegistry registry;

    public RelayMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordChat(String model, boolean success) {
        registry.counter("relay.chat.requests", "model", model, "result", String.valueOf(success)).increment();
    }

    public void recordSwitch(String from, String to) {
        registry.counter("relay.model.switches", "from", from, "to", to).increment();
    }

    public MeterRegistry registry() {
        return registry;
    }
}

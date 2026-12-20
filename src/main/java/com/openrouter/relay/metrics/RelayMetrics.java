package com.openrouter.relay.metrics;

import com.openrouter.relay.operations.OperationalMetricsRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class RelayMetrics {

    private final MeterRegistry registry;
    private final OperationalMetricsRecorder operationalMetrics;

    @Autowired
    public RelayMetrics(MeterRegistry registry, OperationalMetricsRecorder operationalMetrics) {
        this.registry = registry;
        this.operationalMetrics = operationalMetrics == null
                ? OperationalMetricsRecorder.NOOP : operationalMetrics;
    }

    public RelayMetrics(MeterRegistry registry) {
        this(registry, OperationalMetricsRecorder.NOOP);
    }

    public void recordEntryRequest() {
        registry.counter("relay.entry.requests").increment();
        safely(operationalMetrics::incrementEntryRequests);
    }

    public void recordChat(String model, boolean success) {
        registry.counter("relay.chat.requests", "model", model, "result", String.valueOf(success)).increment();
        safely(() -> operationalMetrics.recordChat(success));
    }

    public void recordUpstreamAttempt(String model, boolean success) {
        registry.counter("relay.upstream.attempts", "model", model,
                "result", String.valueOf(success)).increment();
        safely(() -> operationalMetrics.recordUpstreamAttempt(success));
    }

    public void recordSwitch(String from, String to) {
        registry.counter("relay.model.switches", "from", from, "to", to).increment();
        safely(operationalMetrics::incrementSwitch);
    }

    public void recordRateLimit() {
        registry.counter("relay.rate.limited").increment();
        safely(operationalMetrics::incrementRateLimited);
    }

    public void recordQueueRejected() {
        registry.counter("relay.upstream.queue.rejected").increment();
        safely(operationalMetrics::incrementQueueRejected);
    }

    public void recordRateLimitCooldown(String model) {
        registry.counter("relay.model.rate_limit_cooldown", "model", model).increment();
        safely(operationalMetrics::incrementRateLimitCooldown);
    }

    public void recordSwitchReason(String reason) {
        registry.counter("relay.model.switch_reason", "reason", reason).increment();
    }

    public void recordUpstreamBackoff(String model) {
        registry.counter("relay.upstream.backoff", "model", model).increment();
        safely(operationalMetrics::incrementUpstreamBackoff);
    }

    public MeterRegistry registry() {
        return registry;
    }

    private void safely(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ignored) {
            // 持久化运行指标是旁路能力，不能影响请求链路。
        }
    }
}
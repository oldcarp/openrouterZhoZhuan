package com.openrouter.relay.metrics;

import com.openrouter.relay.operations.OperationalMetricsRecorder;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class RelayMetrics {

    private final MeterRegistry registry;
    private final OperationalMetricsRecorder operationalMetrics;
    private final AtomicInteger calibrationExperimentsRunning = new AtomicInteger();

    @Autowired
    public RelayMetrics(MeterRegistry registry, OperationalMetricsRecorder operationalMetrics) {
        this.registry = registry;
        this.operationalMetrics = operationalMetrics == null
                ? OperationalMetricsRecorder.NOOP : operationalMetrics;
        Gauge.builder("relay.calibration.experiment.running", calibrationExperimentsRunning,
                        AtomicInteger::doubleValue)
                .description("Whether this instance currently owns a running calibration experiment")
                .register(registry);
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

    public void recordCalibrationExperimentStarted(String experimentId, String mode) {
        calibrationExperimentsRunning.set(1);
        registry.counter("relay.calibration.experiment.transitions",
                        "experiment", safeTag(experimentId),
                        "mode", safeTag(mode),
                        "status", "RUNNING",
                        "action", "started")
                .increment();
    }

    public void recordCalibrationExperimentTransition(String experimentId, String mode,
                                                       String status, String outcome,
                                                       String action) {
        if (!"RUNNING".equalsIgnoreCase(status)) {
            calibrationExperimentsRunning.set(0);
        }
        registry.counter("relay.calibration.experiment.transitions",
                        "experiment", safeTag(experimentId),
                        "mode", safeTag(mode),
                        "status", safeTag(status),
                        "outcome", safeTag(outcome),
                        "action", safeTag(action))
                .increment();
    }

    public void recordCalibrationExperimentAttempt(String experimentId, String variant,
                                                    boolean success, long latencyMillis,
                                                    boolean rateLimited) {
        long safeLatency = Math.max(0L, latencyMillis);
        String result = success ? "success" : "failure";
        registry.counter("relay.calibration.experiment.attempts",
                        "experiment", safeTag(experimentId),
                        "variant", safeTag(variant),
                        "result", result)
                .increment();
        if (rateLimited) {
            registry.counter("relay.calibration.experiment.rate_limited",
                            "experiment", safeTag(experimentId),
                            "variant", safeTag(variant))
                    .increment();
        }
        registry.timer("relay.calibration.experiment.attempt.latency",
                        "experiment", safeTag(experimentId),
                        "variant", safeTag(variant),
                        "result", result)
                .record(Duration.ofMillis(safeLatency));
    }

    public void recordCalibrationExperimentPlan(String action, String status) {
        registry.counter("relay.calibration.experiment.plan.events",
                        "action", safeTag(action),
                        "status", safeTag(status))
                .increment();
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

    private String safeTag(String value) {
        if (value == null || value.isBlank()) {
            return "none";
        }
        String trimmed = value.trim();
        return trimmed.length() <= 128 ? trimmed : trimmed.substring(0, 128);
    }
}
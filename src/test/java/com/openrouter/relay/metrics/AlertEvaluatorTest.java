package com.openrouter.relay.metrics;

import com.openrouter.relay.config.RelayProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class AlertEvaluatorTest {

    @Test
    void activatesAlertWhenThresholdIsExceededAndResolvesAfterTrafficNormalizes() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RelayProperties properties = alertProperties(1);
        RelayMetrics metrics = new RelayMetrics(registry);
        AlertEvaluator evaluator = new AlertEvaluator(registry, properties);

        for (int index = 0; index < 10; index++) {
            metrics.recordEntryRequest();
            metrics.recordChat("model-a", true);
        }
        for (int index = 0; index < 8; index++) {
            metrics.recordUpstreamAttempt("model-a", true);
        }
        for (int index = 0; index < 2; index++) {
            metrics.recordRateLimit();
            metrics.recordUpstreamAttempt("model-a", false);
        }
        metrics.recordRateLimitCooldown("model-a");
        for (int index = 0; index < 6; index++) {
            metrics.recordSwitch("model-a", "model-b");
        }
        registry.counter("relay.upstream.queue.rejected").increment(2);

        evaluator.evaluateNow();

        Map<String, AlertEvaluator.AlertStatus> active = byName(evaluator);
        assertThat(active.get("queue_rejection_rate").active()).isTrue();
        assertThat(active.get("queue_rejection_rate").rate()).isCloseTo(2.0D / 12.0D, within(0.0001D));
        assertThat(active.get("entry_rate_limit_rate").active()).isTrue();
        assertThat(active.get("entry_rate_limit_rate").rate()).isCloseTo(0.20D, within(0.0001D));
        assertThat(active.get("upstream_429_rate").active()).isTrue();
        assertThat(active.get("model_switch_rate").active()).isTrue();
        assertThat(active.get("upstream_error_rate").active()).isTrue();
        assertThat(registry.get("relay.alert.active").tag("alert", "queue_rejection_rate").gauge().value())
                .isEqualTo(1.0D);

        for (int index = 0; index < 120; index++) {
            metrics.recordEntryRequest();
            metrics.recordUpstreamAttempt("model-a", true);
            metrics.recordChat("model-a", true);
        }
        evaluator.evaluateNow();

        Map<String, AlertEvaluator.AlertStatus> resolved = byName(evaluator);
        assertThat(resolved.values()).allMatch(status -> !status.active());
        assertThat(registry.get("relay.alert.active").tag("alert", "queue_rejection_rate").gauge().value())
                .isZero();
    }

    @Test
    void resolvesWhenCountersAgeOutOfRollingWindow() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RelayProperties properties = alertProperties(1);
        properties.getAlert().setWindowMillis(100L);
        AtomicLong now = new AtomicLong(1_000L);
        RelayMetrics metrics = new RelayMetrics(registry);
        AlertEvaluator evaluator = new AlertEvaluator(registry, properties, now::get);

        metrics.recordEntryRequest();
        metrics.recordRateLimit();
        evaluator.evaluateNow();
        assertThat(byName(evaluator).get("entry_rate_limit_rate").active()).isTrue();

        now.set(1_200L);
        evaluator.evaluateNow();

        AlertEvaluator.AlertStatus status = byName(evaluator).get("entry_rate_limit_rate");
        assertThat(status.active()).isFalse();
        assertThat(status.rate()).isZero();
    }
    @Test
    void suppressesAlertUntilMinimumSamplesAreReached() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RelayProperties properties = alertProperties(5);
        RelayMetrics metrics = new RelayMetrics(registry);
        AlertEvaluator evaluator = new AlertEvaluator(registry, properties);
        metrics.recordEntryRequest();
        metrics.recordRateLimit();
        metrics.recordUpstreamAttempt("model-a", false);
        metrics.recordRateLimitCooldown("model-a");
        metrics.recordSwitch("model-a", "model-b");
        metrics.recordChat("model-a", true);
        registry.counter("relay.upstream.queue.rejected").increment(1);

        evaluator.evaluateNow();

        assertThat(byName(evaluator).values()).allMatch(status -> !status.active());
        assertThat(evaluator.statuses()).hasSize(5);
        assertThat(evaluator.lastEvaluatedAtEpochMilli()).isPositive();
    }

    private RelayProperties alertProperties(int minimumSamples) {
        RelayProperties properties = new RelayProperties();
        properties.getAlert().setEnabled(true);
        properties.getAlert().setMinimumSamples(minimumSamples);
        return properties;
    }

    private Map<String, AlertEvaluator.AlertStatus> byName(AlertEvaluator evaluator) {
        return evaluator.statuses().stream()
                .collect(Collectors.toMap(AlertEvaluator.AlertStatus::alert, Function.identity()));
    }

    private org.assertj.core.data.Offset<Double> within(double value) {
        return org.assertj.core.data.Offset.offset(value);
    }
}
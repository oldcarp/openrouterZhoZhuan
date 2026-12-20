package com.openrouter.relay.metrics;

import com.openrouter.relay.config.RelayProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * 基于本实例 Micrometer 计数器的滑动采样阈值告警。
 * 多实例生产环境以 Prometheus/Alertmanager 聚合告警为主，本评估器用于单实例自检和管理接口展示。
 */
@Slf4j
@Component
public class AlertEvaluator {

    private static final String QUEUE_REJECTED = "relay.upstream.queue.rejected";
    private static final String ENTRY_REQUESTS = "relay.entry.requests";
    private static final String RATE_LIMITED = "relay.rate.limited";
    private static final String UPSTREAM_ATTEMPTS = "relay.upstream.attempts";
    private static final String RATE_LIMIT_COOLDOWN = "relay.model.rate_limit_cooldown";
    private static final String MODEL_SWITCHES = "relay.model.switches";
    private static final String CHAT_REQUESTS = "relay.chat.requests";

    private static final int MAX_SAMPLES = 1_000;

    private final MeterRegistry registry;
    private final RelayProperties.Alert config;
    private final LongSupplier clock;
    private final Map<String, AlertState> states = new LinkedHashMap<>();
    private final Deque<Sample> history = new ArrayDeque<>();
    private Counters lastSnapshot;
    private long lastEvaluatedAtEpochMilli;

    @Autowired
    public AlertEvaluator(MeterRegistry registry, RelayProperties properties) {
        this(registry, properties, System::currentTimeMillis);
    }

    AlertEvaluator(MeterRegistry registry, RelayProperties properties, LongSupplier clock) {
        this.registry = registry;
        this.config = properties.getAlert();
        this.clock = clock;
        registerState("queue_rejection_rate");
        registerState("entry_rate_limit_rate");
        registerState("upstream_429_rate");
        registerState("model_switch_rate");
        registerState("upstream_error_rate");
        this.lastEvaluatedAtEpochMilli = clock.getAsLong();
        this.lastSnapshot = snapshot();
        this.history.addLast(new Sample(lastEvaluatedAtEpochMilli, lastSnapshot));
    }

    @Scheduled(fixedDelayString = "${relay.alert.evaluation-interval-millis:60000}",
            initialDelayString = "${relay.alert.initial-delay-millis:30000}")
    public void scheduledEvaluate() {
        evaluateNow();
    }

    public synchronized void evaluateNow() {
        if (!config.isEnabled()) {
            return;
        }
        long now = clock.getAsLong();
        Counters current = snapshot();
        Counters baseline = windowBaseline(now);
        Counters delta = current.minus(baseline);
        int minimumSamples = Math.max(1, config.getMinimumSamples());

        double queueDenominator = delta.upstreamAttempts() + delta.queueRejected();
        update("queue_rejection_rate", delta.queueRejected(), queueDenominator,
                config.getQueueRejectionRate(), minimumSamples, now);
        update("entry_rate_limit_rate", delta.rateLimited(), delta.entryRequests(),
                config.getEntryRateLimitRate(), minimumSamples, now);
        update("upstream_429_rate", delta.rateLimitCooldown(), delta.upstreamAttempts(),
                config.getUpstream429Rate(), minimumSamples, now);
        update("model_switch_rate", delta.modelSwitches(), delta.chatRequests(),
                config.getSwitchRate(), minimumSamples, now);
        update("upstream_error_rate", delta.upstreamFailures(), delta.upstreamAttempts(),
                config.getUpstreamErrorRate(), minimumSamples, now);

        history.addLast(new Sample(now, current));
        while (history.size() > MAX_SAMPLES) {
            history.removeFirst();
        }
        lastSnapshot = current;
        lastEvaluatedAtEpochMilli = now;
    }

    private Counters windowBaseline(long now) {
        long cutoff = now - Math.max(1L, config.getWindowMillis());
        while (!history.isEmpty() && history.peekFirst().timestamp() < cutoff) {
            history.removeFirst();
        }
        return history.isEmpty() ? lastSnapshot : history.peekFirst().counters();
    }

    public List<AlertStatus> statuses() {
        List<AlertStatus> result = new ArrayList<>();
        states.forEach((name, state) -> result.add(state.status.get()));
        return List.copyOf(result);
    }

    public long lastEvaluatedAtEpochMilli() {
        return lastEvaluatedAtEpochMilli;
    }

    private void update(String name, double numerator, double denominator,
                        double threshold, int minimumSamples, long now) {
        double rate = denominator >= minimumSamples && denominator > 0.0D
                ? numerator / denominator : 0.0D;
        boolean active = denominator >= minimumSamples && rate >= threshold;
        AlertState state = states.get(name);
        boolean wasActive = state.active.get() == 1;
        state.rate.set(rate);
        state.active.set(active ? 1 : 0);
        state.status.set(new AlertStatus(name, active, rate, threshold,
                numerator, denominator, (long) Math.max(0.0D, denominator), now));
        if (active && !wasActive) {
            log.warn("监控告警触发: alert={}, rate={}, threshold={}, numerator={}, denominator={}",
                    name, String.format("%.4f", rate), threshold, numerator, denominator);
        } else if (!active && wasActive) {
            log.info("监控告警恢复: alert={}, rate={}, threshold={}", name,
                    String.format("%.4f", rate), threshold);
        }
    }

    private void registerState(String name) {
        AlertState state = new AlertState(name);
        states.put(name, state);
        Gauge.builder("relay.alert.rate", state.rate, AtomicReference::get)
                .tag("alert", name)
                .register(registry);
        Gauge.builder("relay.alert.active", state.active, AtomicInteger::get)
                .tag("alert", name)
                .register(registry);
    }

    private Counters snapshot() {
        return new Counters(
                total(QUEUE_REJECTED),
                total(ENTRY_REQUESTS),
                total(RATE_LIMITED),
                total(UPSTREAM_ATTEMPTS),
                total(UPSTREAM_ATTEMPTS, "result", "false"),
                total(RATE_LIMIT_COOLDOWN),
                total(MODEL_SWITCHES),
                total(CHAT_REQUESTS));
    }

    private double total(String name) {
        return registry.find(name).counters().stream()
                .mapToDouble(Counter::count)
                .sum();
    }

    private double total(String name, String tagKey, String tagValue) {
        return registry.find(name).tag(tagKey, tagValue).counters().stream()
                .mapToDouble(Counter::count)
                .sum();
    }

    private static final class AlertState {
        private final AtomicReference<Double> rate = new AtomicReference<>(0.0D);
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicReference<AlertStatus> status;

        private AlertState(String name) {
            this.status = new AtomicReference<>(
                    new AlertStatus(name, false, 0.0D, 0.0D, 0.0D, 0.0D, 0L, 0L));
        }
    }

    private record Sample(long timestamp, Counters counters) {
    }

    private record Counters(
            double queueRejected,
            double entryRequests,
            double rateLimited,
            double upstreamAttempts,
            double upstreamFailures,
            double rateLimitCooldown,
            double modelSwitches,
            double chatRequests
    ) {
        private Counters minus(Counters before) {
            return new Counters(
                    delta(queueRejected, before.queueRejected),
                    delta(entryRequests, before.entryRequests),
                    delta(rateLimited, before.rateLimited),
                    delta(upstreamAttempts, before.upstreamAttempts),
                    delta(upstreamFailures, before.upstreamFailures),
                    delta(rateLimitCooldown, before.rateLimitCooldown),
                    delta(modelSwitches, before.modelSwitches),
                    delta(chatRequests, before.chatRequests));
        }

        private static double delta(double current, double before) {
            return Math.max(0.0D, current - before);
        }
    }

    public record AlertStatus(
            String alert,
            boolean active,
            double rate,
            double threshold,
            double numerator,
            double denominator,
            long samples,
            long evaluatedAtEpochMilli
    ) {
    }
}
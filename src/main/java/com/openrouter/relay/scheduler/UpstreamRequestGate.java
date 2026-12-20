package com.openrouter.relay.scheduler;

import com.openrouter.relay.coordination.InMemoryLeaseLockManager;
import com.openrouter.relay.coordination.LeaseLockManager;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.RelayMetrics;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 上游免费模型并发闸门。
 * 通过共享租约槽位限制所有实例合计的同时上游请求数，避免多实例放大免费 RPM 消耗。
 */
public class UpstreamRequestGate {

    private static final String SLOT_PREFIX = "upstream:slot:";

    private final int maxConcurrentRequests;
    private final MeterRegistry meterRegistry;
    private final LeaseLockManager lockManager;
    private final Duration leaseDuration;
    private final Duration waitTimeout;
    private final AtomicInteger localActive = new AtomicInteger();
    private final Runnable queueRejectedHook;

    public UpstreamRequestGate(int maxConcurrentRequests, MeterRegistry meterRegistry) {
        this(maxConcurrentRequests, meterRegistry, new InMemoryLeaseLockManager(),
                Duration.ofSeconds(30), Duration.ofMillis(200));
    }

    public UpstreamRequestGate(int maxConcurrentRequests, RelayMetrics metrics,
                               LeaseLockManager lockManager, Duration leaseDuration, Duration waitTimeout) {
        this(maxConcurrentRequests, metrics.registry(), lockManager, leaseDuration, waitTimeout,
                metrics::recordQueueRejected);
    }

    public UpstreamRequestGate(int maxConcurrentRequests,
                               MeterRegistry meterRegistry,
                               LeaseLockManager lockManager,
                               Duration leaseDuration,
                               Duration waitTimeout) {
        this(maxConcurrentRequests, meterRegistry, lockManager, leaseDuration, waitTimeout, null);
    }

    private UpstreamRequestGate(int maxConcurrentRequests,
                                MeterRegistry meterRegistry,
                                LeaseLockManager lockManager,
                                Duration leaseDuration,
                                Duration waitTimeout,
                                Runnable queueRejectedHook) {
        this.maxConcurrentRequests = Math.max(1, maxConcurrentRequests);
        this.queueRejectedHook = queueRejectedHook;
        this.meterRegistry = meterRegistry;
        this.lockManager = lockManager;
        this.leaseDuration = leaseDuration;
        this.waitTimeout = waitTimeout;
        Gauge.builder("relay.upstream.queue.size", localActive,
                        active -> Math.max(0, this.maxConcurrentRequests - active.get()))
                .register(meterRegistry);
        Gauge.builder("relay.upstream.queue.active", localActive, AtomicInteger::get)
                .register(meterRegistry);
    }

    public AutoCloseable acquire() {
        long deadline = System.currentTimeMillis() + Math.max(0L, waitTimeout.toMillis());
        while (true) {
            int start = ThreadLocalRandom.current().nextInt(maxConcurrentRequests);
            for (int offset = 0; offset < maxConcurrentRequests; offset++) {
                int slot = (start + offset) % maxConcurrentRequests;
                Optional<LeaseLockManager.Lease> lease = lockManager.tryAcquire(
                        SLOT_PREFIX + slot, leaseDuration);
                if (lease.isPresent()) {
                    localActive.incrementAndGet();
                    return releaseHandle(lease.get());
                }
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0L) {
                if (queueRejectedHook != null) {
                    queueRejectedHook.run();
                } else {
                    meterRegistry.counter("relay.upstream.queue.rejected").increment();
                }
                throw ApiException.unavailable("上游并发队列已满，请稍后重试");
            }
            try {
                Thread.sleep(Math.min(25L, remaining));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw ApiException.unavailable("等待上游并发许可被中断");
            }
        }
    }

    private AutoCloseable releaseHandle(LeaseLockManager.Lease lease) {
        AtomicBoolean released = new AtomicBoolean();
        return () -> {
            if (released.compareAndSet(false, true)) {
                try {
                    lease.close();
                } finally {
                    localActive.decrementAndGet();
                }
            }
        };
    }
}
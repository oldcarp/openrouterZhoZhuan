package com.openrouter.relay.scheduler;

import com.openrouter.relay.exception.ApiException;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 上游免费模型并发闸门。
 * 限制同时向上游发起的聊天请求数，避免多用户并发一次性消耗免费 RPM。
 */
public class UpstreamRequestGate {

    private final Semaphore permits;
    private final MeterRegistry meterRegistry;

    public UpstreamRequestGate(int maxConcurrentRequests, MeterRegistry meterRegistry) {
        this.permits = new Semaphore(Math.max(1, maxConcurrentRequests), true);
        this.meterRegistry = meterRegistry;
    }

    public AutoCloseable acquire() {
        try {
            if (!permits.tryAcquire(200, TimeUnit.MILLISECONDS)) {
                meterRegistry.counter("relay.upstream.queue.rejected").increment();
                throw ApiException.unavailable("上游并发队列已满，请稍后重试");
            }
            meterRegistry.gauge("relay.upstream.queue.size", permits, semaphore -> semaphore.availablePermits());
            AtomicBoolean released = new AtomicBoolean();
            return () -> {
                if (released.compareAndSet(false, true)) {
                    permits.release();
                }
            };
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw ApiException.unavailable("等待上游并发许可被中断");
        }
    }
}
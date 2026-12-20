package com.openrouter.relay.coordination;

import java.time.Duration;
import java.util.Optional;

/**
 * 跨实例互斥与租约协调。实现必须保证同一 key 任意时刻最多只有一个有效持有者。
 */
public interface LeaseLockManager extends AutoCloseable {

    Lease acquire(String key, Duration leaseDuration, Duration waitTimeout);

    Optional<Lease> tryAcquire(String key, Duration leaseDuration);

    @Override
    default void close() {
    }

    interface Lease extends AutoCloseable {
        String key();

        boolean isHeld();

        @Override
        void close();
    }
}
package com.openrouter.relay.coordination;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 单实例内存租约实现，主要用于单元测试和不共享数据库的本地场景。
 */
public class InMemoryLeaseLockManager extends AbstractLeaseLockManager {

    private final ConcurrentHashMap<String, Entry> locks = new ConcurrentHashMap<>();

    public InMemoryLeaseLockManager() {
        this("memory");
    }

    public InMemoryLeaseLockManager(String instanceId) {
        super(instanceId);
    }

    @Override
    protected boolean tryAcquireOnce(String key, String owner, long expiresAt) {
        long now = now();
        AtomicBoolean acquired = new AtomicBoolean();
        locks.compute(key, (ignored, current) -> {
            if (current == null || current.expiresAt() <= now) {
                acquired.set(true);
                return new Entry(owner, expiresAt);
            }
            return current;
        });
        return acquired.get();
    }

    @Override
    protected boolean renewOnce(String key, String owner, long expiresAt) {
        long now = now();
        AtomicBoolean renewed = new AtomicBoolean();
        locks.computeIfPresent(key, (ignored, current) -> {
            if (current.owner().equals(owner) && current.expiresAt() > now) {
                renewed.set(true);
                return new Entry(owner, expiresAt);
            }
            return current;
        });
        return renewed.get();
    }

    @Override
    protected boolean releaseOnce(String key, String owner) {
        AtomicBoolean released = new AtomicBoolean();
        locks.computeIfPresent(key, (ignored, current) -> {
            if (current.owner().equals(owner)) {
                released.set(true);
                return null;
            }
            return current;
        });
        return released.get();
    }

    private record Entry(String owner, long expiresAt) {
    }
}
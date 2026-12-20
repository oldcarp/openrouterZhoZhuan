package com.openrouter.relay.coordination;

import com.openrouter.relay.exception.ApiException;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 统一处理租约获取重试、心跳续期和幂等释放。具体存储由子类实现。
 */
@Slf4j
public abstract class AbstractLeaseLockManager implements LeaseLockManager {

    private static final long MIN_POLL_MILLIS = 10L;
    private static final long MAX_POLL_MILLIS = 50L;

    private final String instanceId;
    private final ScheduledExecutorService heartbeatExecutor;
    private final ConcurrentHashMap<String, ManagedLease> localLeases = new ConcurrentHashMap<>();

    protected AbstractLeaseLockManager(String instanceId) {
        this.instanceId = instanceId == null || instanceId.isBlank()
                ? "instance-" + UUID.randomUUID()
                : instanceId;
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "relay-lease-heartbeat");
            thread.setDaemon(true);
            return thread;
        };
        this.heartbeatExecutor = Executors.newScheduledThreadPool(1, factory);
    }

    protected abstract boolean tryAcquireOnce(String key, String owner, long expiresAt);

    protected abstract boolean renewOnce(String key, String owner, long expiresAt);

    protected abstract boolean releaseOnce(String key, String owner);

    protected long now() {
        return System.currentTimeMillis();
    }

    @Override
    public Optional<Lease> tryAcquire(String key, Duration leaseDuration) {
        validate(key, leaseDuration);
        String owner = instanceId + ":" + UUID.randomUUID();
        long expiresAt = now() + leaseDuration.toMillis();
        if (!tryAcquireOnce(key, owner, expiresAt)) {
            return Optional.empty();
        }
        ManagedLease lease = new ManagedLease(key, owner, leaseDuration);
        localLeases.put(owner, lease);
        lease.startHeartbeat();
        return Optional.of(lease);
    }

    @Override
    public Lease acquire(String key, Duration leaseDuration, Duration waitTimeout) {
        validate(key, leaseDuration);
        validateWait(waitTimeout);
        long deadline = now() + Math.max(0L, waitTimeout.toMillis());
        while (true) {
            Optional<Lease> lease = tryAcquire(key, leaseDuration);
            if (lease.isPresent()) {
                return lease.get();
            }
            long remaining = deadline - now();
            if (remaining <= 0L) {
                throw ApiException.unavailable("等待共享锁超时: " + key);
            }
            try {
                long sleep = Math.max(MIN_POLL_MILLIS, Math.min(MAX_POLL_MILLIS, remaining));
                Thread.sleep(sleep);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw ApiException.unavailable("等待共享锁时被中断");
            }
        }
    }

    @Override
    public void close() {
        localLeases.values().forEach(ManagedLease::close);
        localLeases.clear();
        heartbeatExecutor.shutdownNow();
    }

    private void validate(String key, Duration leaseDuration) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("锁 key 不能为空");
        }
        if (leaseDuration == null || leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("租约时长必须大于 0");
        }
    }

    private void validateWait(Duration waitTimeout) {
        if (waitTimeout == null || waitTimeout.isNegative()) {
            throw new IllegalArgumentException("等待时长不能为负");
        }
    }

    private final class ManagedLease implements Lease {
        private final String key;
        private final String owner;
        private final long leaseMillis;
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile boolean held = true;
        private volatile ScheduledFuture<?> heartbeat;

        private ManagedLease(String key, String owner, Duration leaseDuration) {
            this.key = key;
            this.owner = owner;
            this.leaseMillis = leaseDuration.toMillis();
        }

        private void startHeartbeat() {
            long interval = Math.max(20L, leaseMillis / 3L);
            heartbeat = heartbeatExecutor.scheduleAtFixedRate(this::renew,
                    interval, interval, TimeUnit.MILLISECONDS);
        }

        private void renew() {
            if (closed.get() || !held) {
                return;
            }
            try {
                if (!renewOnce(key, owner, now() + leaseMillis)) {
                    held = false;
                    cancelHeartbeat();
                    log.warn("共享租约已失效: key={}, owner={}", key, owner);
                }
            } catch (RuntimeException exception) {
                log.warn("共享租约续期失败: key={}, owner={}, reason={}",
                        key, owner, exception.getMessage());
            }
        }

        private void cancelHeartbeat() {
            ScheduledFuture<?> current = heartbeat;
            if (current != null) {
                current.cancel(false);
            }
        }

        @Override
        public String key() {
            return key;
        }

        @Override
        public boolean isHeld() {
            return held && !closed.get();
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            cancelHeartbeat();
            try {
                releaseOnce(key, owner);
            } catch (RuntimeException exception) {
                log.warn("释放共享租约失败，等待租约自然过期: key={}, owner={}, reason={}",
                        key, owner, exception.getMessage());
            } finally {
                held = false;
                localLeases.remove(owner, this);
            }
        }
    }
}
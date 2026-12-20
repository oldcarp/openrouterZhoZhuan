package com.openrouter.relay.coordination;

import java.time.Duration;
import java.util.Optional;

/**
 * 定时/全局维护任务租约，保证同一任务在多实例中仅由一个实例执行。
 */
public class DistributedJobGuard {

    private final LeaseLockManager lockManager;
    private final Duration leaseDuration;

    public DistributedJobGuard(LeaseLockManager lockManager, Duration leaseDuration) {
        this.lockManager = lockManager;
        this.leaseDuration = leaseDuration;
    }

    public Optional<LeaseLockManager.Lease> tryAcquire(String jobName) {
        return lockManager.tryAcquire("job:" + jobName, leaseDuration);
    }
}
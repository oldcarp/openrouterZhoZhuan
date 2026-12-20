package com.openrouter.relay.coordination;

import com.openrouter.relay.api.interceptor.JdbcSlidingWindowRateLimitStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class CoordinationCleanupScheduler {

    private final JdbcLeaseLockManager leaseLockManager;
    private final JdbcSlidingWindowRateLimitStrategy rateLimitStrategy;

    @Scheduled(fixedDelayString = "${relay.coordination.cleanup-interval-millis:3600000}",
            initialDelayString = "${relay.coordination.cleanup-initial-delay-millis:300000}")
    public void cleanup() {
        int expiredLocks = leaseLockManager.purgeExpired();
        int expiredRateEvents = rateLimitStrategy.purgeExpired();
        if (expiredLocks > 0 || expiredRateEvents > 0) {
            log.info("已清理过期协调记录: locks={}, rate_events={}", expiredLocks, expiredRateEvents);
        }
    }
}
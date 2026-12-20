package com.openrouter.relay.governance;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class DataGovernanceScheduler {

    private final DataGovernanceService governanceService;

    @Scheduled(fixedDelayString = "${relay.governance.cleanup-interval-millis:86400000}",
            initialDelayString = "${relay.governance.initial-delay-millis:120000}")
    public void cleanup() {
        try {
            GovernanceCleanupResult result = governanceService.scheduledCleanup();
            if (result != null) {
                long deleted = result.datasets().stream()
                        .mapToLong(GovernanceCleanupResult.DatasetCleanup::deletedRows)
                        .sum();
                log.info("数据治理定时清理完成: deletedRows={}, dryRun={}", deleted, result.dryRun());
            }
        } catch (RuntimeException exception) {
            log.warn("数据治理定时清理失败", exception);
        }
    }
}
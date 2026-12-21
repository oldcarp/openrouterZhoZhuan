package com.openrouter.relay.governance;

import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.coordination.DistributedJobGuard;
import com.openrouter.relay.coordination.LeaseLockManager;
import com.openrouter.relay.operations.OperationalEventService;
import com.openrouter.relay.operations.OperationalEventSpec;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class GovernanceArchiveVerificationScheduler {

    private static final String JOB_NAME = "governance-archive-verification";

    private final GovernanceArchiveObjectService objectService;
    private final RelayProperties properties;
    private final DistributedJobGuard jobGuard;
    private final ManagementAuditService auditService;
    private final OperationalEventService eventService;

    @Scheduled(fixedDelayString = "${relay.governance.archive.verification-interval-millis:86400000}",
            initialDelayString = "${relay.governance.archive.verification-initial-delay-millis:300000}")
    public void scheduledVerification() {
        RelayProperties.Governance.Archive config = properties.getGovernance().getArchive();
        if (!config.isVerificationEnabled()) {
            return;
        }
        try {
            Optional<LeaseLockManager.Lease> lease = jobGuard == null
                    ? Optional.empty() : jobGuard.tryAcquire(JOB_NAME);
            if (jobGuard != null && lease.isEmpty()) {
                log.debug("其他实例正在校验治理归档对象，本实例跳过");
                return;
            }
            if (lease.isPresent()) {
                try (LeaseLockManager.Lease ignored = lease.get()) {
                    runVerification();
                }
            } else {
                runVerification();
            }
        } catch (RuntimeException exception) {
            log.warn("治理归档对象定时校验失败", exception);
            recordEvent("failed", "governance_archive_verification_job_failed",
                    exception.getMessage());
        }
    }

    private void runVerification() {
        RelayProperties.Governance.Archive config = properties.getGovernance().getArchive();
        List<GovernanceArchiveVerificationResult> results =
                objectService.verifyBatch(config.getVerificationBatchSize());
        if (results.isEmpty()) {
            return;
        }
        long healthy = 0L;
        long restoreHealthy = 0L;
        long failed = 0L;
        for (GovernanceArchiveVerificationResult result : results) {
            if (result.healthy()) {
                healthy++;
            } else {
                failed++;
            }
            if (result.restoreRequested() && result.restoreVerified()) {
                restoreHealthy++;
            }
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("job", JOB_NAME);
        details.put("processed", results.size());
        details.put("healthy", healthy);
        details.put("failed", failed);
        details.put("restoreRequested", config.isRestoreVerificationEnabled());
        details.put("restoreHealthy", restoreHealthy);
        try {
            auditService.record(null, "governance.archive_objects.verify_batch",
                    "GOVERNANCE_ARCHIVE_OBJECT", "batch", details);
        } catch (RuntimeException exception) {
            log.warn("记录治理归档对象批量校验审计失败", exception);
        }
        if (failed > 0L || (config.isRestoreVerificationEnabled() && restoreHealthy < results.size())) {
            recordEvent("degraded", "governance_archive_verification_failed",
                    "processed=" + results.size() + ",healthy=" + healthy
                            + ",failed=" + failed + ",restoreHealthy=" + restoreHealthy);
        }
    }

    private void recordEvent(String status, String eventType, String details) {
        if (eventService == null) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("job", JOB_NAME);
            if (details != null && !details.isBlank()) {
                payload.put("detail", details.length() > 512 ? details.substring(0, 512) : details);
            }
            eventService.record(new OperationalEventSpec(
                    eventType, status, "governance-archive-verification-scheduler", null, payload));
        } catch (RuntimeException exception) {
            log.warn("记录治理归档对象校验运维事件失败", exception);
        }
    }
}
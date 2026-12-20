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
import java.util.Map;
import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class GovernanceSnapshotScheduler {

    private static final String JOB_NAME = "governance-report-snapshot";

    private final GovernanceSnapshotService snapshotService;
    private final RelayProperties properties;
    private final DistributedJobGuard jobGuard;
    private final ManagementAuditService auditService;
    private final OperationalEventService eventService;

    @Scheduled(fixedDelayString = "${relay.governance.snapshot.interval-millis:86400000}",
            initialDelayString = "${relay.governance.snapshot.initial-delay-millis:300000}")
    public void scheduledSnapshot() {
        if (!properties.getGovernance().getSnapshot().isEnabled()) {
            return;
        }
        try {
            Optional<LeaseLockManager.Lease> lease = jobGuard == null
                    ? Optional.empty() : jobGuard.tryAcquire(JOB_NAME);
            if (jobGuard != null && lease.isEmpty()) {
                log.debug("其他实例正在生成治理快照，本实例跳过");
                return;
            }
            if (lease.isPresent()) {
                try (LeaseLockManager.Lease ignored = lease.get()) {
                    runSnapshot();
                }
            } else {
                runSnapshot();
            }
        } catch (RuntimeException exception) {
            log.warn("治理快照定时任务失败", exception);
            recordEvent("failed", "governance_snapshot_schedule_failed", exception.getMessage());
        }
    }

    private void runSnapshot() {
        try {
            GovernanceReportSnapshotEntity snapshot = snapshotService.create("SCHEDULED");
            auditCreated(snapshot);
            if ("FAILED".equals(snapshot.getArchiveStatus())) {
                recordEvent("degraded", "governance_snapshot_archive_failed",
                        snapshot.getArchiveError());
            }
        } catch (RuntimeException exception) {
            log.warn("生成治理快照失败", exception);
            recordEvent("failed", "governance_snapshot_create_failed", exception.getMessage());
        }
    }

    private void auditCreated(GovernanceReportSnapshotEntity snapshot) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("triggerType", snapshot.getTriggerType());
        details.put("datasetCount", snapshot.getDatasetCount());
        details.put("totalRows", snapshot.getTotalRows());
        details.put("eligibleRows", snapshot.getEligibleRows());
        details.put("archiveStatus", snapshot.getArchiveStatus());
        details.put("archiveTarget", snapshot.getArchiveTarget());
        details.put("archiveLocation", snapshot.getArchiveLocation());
        details.put("payloadHash", snapshot.getPayloadHash());
        details.put("payloadSizeBytes", snapshot.getPayloadSizeBytes());
        try {
            auditService.record(null, "governance.snapshot.auto_create", "GOVERNANCE_SNAPSHOT",
                    snapshot.getId(), details);
        } catch (RuntimeException exception) {
            log.warn("记录治理快照自动审计失败, snapshot={}", snapshot.getId(), exception);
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
                    eventType, status, "governance-snapshot-scheduler", null, payload));
        } catch (RuntimeException exception) {
            log.warn("记录治理快照运维事件失败", exception);
        }
    }
}
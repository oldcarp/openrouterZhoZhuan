package com.openrouter.relay.governance;

import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.operations.OperationalEventService;
import com.openrouter.relay.operations.OperationalEventSpec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GovernanceSnapshotSchedulerTest {

    private final GovernanceSnapshotService snapshotService = mock(GovernanceSnapshotService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final OperationalEventService eventService = mock(OperationalEventService.class);
    private final RelayProperties properties = new RelayProperties();
    private final GovernanceSnapshotScheduler scheduler =
            new GovernanceSnapshotScheduler(snapshotService, properties, null, auditService, eventService);

    @Test
    void createsScheduledSnapshotAndRecordsAutomaticAudit() {
        GovernanceReportSnapshotEntity snapshot = snapshot("snap-1", "ARCHIVED", null);
        when(snapshotService.create("SCHEDULED")).thenReturn(snapshot);

        scheduler.scheduledSnapshot();

        verify(auditService).record(isNull(), eq("governance.snapshot.auto_create"),
                eq("GOVERNANCE_SNAPSHOT"), eq("snap-1"), anyMap());
        verify(eventService, never()).record(any(OperationalEventSpec.class));
    }

    @Test
    void recordsDegradedOperationalEventWhenArchiveFails() {
        GovernanceReportSnapshotEntity snapshot = snapshot("snap-1", "FAILED", "disk full");
        when(snapshotService.create("SCHEDULED")).thenReturn(snapshot);

        scheduler.scheduledSnapshot();

        ArgumentCaptor<OperationalEventSpec> event = ArgumentCaptor.forClass(OperationalEventSpec.class);
        verify(eventService).record(event.capture());
        assertThat(event.getValue().eventType()).isEqualTo("governance_snapshot_archive_failed");
        assertThat(event.getValue().status()).isEqualTo("degraded");
        assertThat(event.getValue().details()).containsEntry("detail", "disk full");
    }

    @Test
    void respectsDisabledConfiguration() {
        properties.getGovernance().getSnapshot().setEnabled(false);

        scheduler.scheduledSnapshot();

        verifyNoInteractions(snapshotService, auditService, eventService);
    }

    private GovernanceReportSnapshotEntity snapshot(String id, String archiveStatus, String archiveError) {
        GovernanceReportSnapshotEntity entity = new GovernanceReportSnapshotEntity();
        entity.setId(id);
        entity.setGeneratedAt(LocalDateTime.now());
        entity.setTriggerType("SCHEDULED");
        entity.setDatasetCount(10);
        entity.setTotalRows(100);
        entity.setEligibleRows(5);
        entity.setArchiveStatus(archiveStatus);
        entity.setArchiveTarget("LOCAL");
        entity.setArchiveLocation("ARCHIVED".equals(archiveStatus) ? "/tmp/snap.json" : null);
        entity.setArchiveError(archiveError);
        entity.setPayloadHash("a".repeat(64));
        entity.setPayloadSizeBytes(1_000);
        return entity;
    }
}
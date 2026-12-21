package com.openrouter.relay.governance;

import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.operations.OperationalEventService;
import com.openrouter.relay.operations.OperationalEventSpec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;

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

class GovernanceArchiveVerificationSchedulerTest {

    private final GovernanceArchiveObjectService objectService = mock(GovernanceArchiveObjectService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final OperationalEventService eventService = mock(OperationalEventService.class);
    private final RelayProperties properties = new RelayProperties();
    private final GovernanceArchiveVerificationScheduler scheduler =
            new GovernanceArchiveVerificationScheduler(objectService, properties, null,
                    auditService, eventService);

    @Test
    void verifiesBatchWritesAuditAndAvoidsFailureEventWhenHealthy() {
        properties.getGovernance().getArchive().setVerificationBatchSize(5);
        when(objectService.verifyBatch(5)).thenReturn(List.of(
                result("obj-1", "VERIFIED", true, true),
                result("obj-2", "VERIFIED", true, true)));

        scheduler.scheduledVerification();

        verify(objectService).verifyBatch(5);
        verify(auditService).record(isNull(), eq("governance.archive_objects.verify_batch"),
                eq("GOVERNANCE_ARCHIVE_OBJECT"), eq("batch"), anyMap());
        verify(eventService, never()).record(any(OperationalEventSpec.class));
    }

    @Test
    void recordsDegradedEventWhenObjectOrRestoreVerificationFails() {
        when(objectService.verifyBatch(20)).thenReturn(List.of(
                result("obj-1", "CORRUPTED", true, false),
                result("obj-2", "VERIFIED", true, true)));

        scheduler.scheduledVerification();

        ArgumentCaptor<OperationalEventSpec> event = ArgumentCaptor.forClass(OperationalEventSpec.class);
        verify(eventService).record(event.capture());
        assertThat(event.getValue().eventType()).isEqualTo("governance_archive_verification_failed");
        assertThat(event.getValue().status()).isEqualTo("degraded");
        assertThat(event.getValue().details()).containsEntry("detail",
                "processed=2,healthy=1,failed=1,restoreHealthy=1");
    }

    @Test
    void respectsDisabledConfiguration() {
        properties.getGovernance().getArchive().setVerificationEnabled(false);

        scheduler.scheduledVerification();

        verifyNoInteractions(objectService, auditService, eventService);
    }

    private GovernanceArchiveVerificationResult result(String id, String status,
                                                        boolean restoreRequested,
                                                        boolean restoreVerified) {
        LocalDateTime now = LocalDateTime.now();
        return new GovernanceArchiveVerificationResult(id, "snap-" + id, "LOCAL", status,
                "UNVERIFIED", "a".repeat(64), "a".repeat(64), 10, 10,
                "VERIFIED".equals(status), "VERIFIED".equals(status), restoreRequested,
                restoreVerified, restoreVerified ? "VERIFIED" : "FAILED", null, now);
    }
}

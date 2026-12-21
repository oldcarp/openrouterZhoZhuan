package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.GovernanceArchiveLifecyclePolicyResponse;
import com.openrouter.relay.api.dto.GovernanceArchiveObjectResponse;
import com.openrouter.relay.api.dto.GovernanceArchiveObjectStatsResponse;
import com.openrouter.relay.api.dto.GovernanceArchiveVerificationResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.governance.GovernanceArchiveLifecyclePolicy;
import com.openrouter.relay.governance.GovernanceArchiveObjectEntity;
import com.openrouter.relay.governance.GovernanceArchiveObjectService;
import com.openrouter.relay.governance.GovernanceArchiveObjectStats;
import com.openrouter.relay.governance.GovernanceArchiveVerificationResult;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminGovernanceArchiveObjectControllerTest {

    private final GovernanceArchiveObjectService objectService = mock(GovernanceArchiveObjectService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminGovernanceArchiveObjectController controller =
            new AdminGovernanceArchiveObjectController(objectService, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request("USER");
        assertThatThrownBy(() -> controller.list(null, null, null, null, null, 20, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void listsIndexesStatsAndLifecyclePolicy() {
        HttpServletRequest request = request("ADMIN");
        GovernanceArchiveObjectEntity entity = entity("obj-1");
        when(objectService.list("LOCAL", "VERIFIED", null, "ACTIVE", "snap-1", 20))
                .thenReturn(List.of(entity));
        when(objectService.lifecycleStateFor(entity)).thenReturn("ACTIVE");
        when(objectService.stats()).thenReturn(new GovernanceArchiveObjectStats(
                LocalDateTime.now(), 1, 11, Map.of("LOCAL", 1L), Map.of("VERIFIED", 1L),
                Map.of("VERIFIED", 1L), Map.of("ACTIVE", 1L), 0, 0));
        when(objectService.lifecyclePolicy()).thenReturn(new GovernanceArchiveLifecyclePolicy(
                LocalDateTime.now(), "local", 365, "rule", "bucket", "prefix/", "/tmp",
                false, 0, 1, 0, Map.of("id", "rule", "status", "Disabled")));

        List<GovernanceArchiveObjectResponse> objects =
                controller.list("LOCAL", "VERIFIED", null, "ACTIVE", "snap-1", 20, request);
        GovernanceArchiveObjectStatsResponse stats = controller.stats(request);
        GovernanceArchiveLifecyclePolicyResponse policy = controller.lifecyclePolicy(request);

        assertThat(objects).singleElement().satisfies(item -> {
            assertThat(item.getId()).isEqualTo("obj-1");
            assertThat(item.getChecksumSha256()).hasSize(64);
            assertThat(item.getLifecycleState()).isEqualTo("ACTIVE");
            assertThat(item.isLifecycleDue()).isFalse();
        });
        assertThat(stats.getTotalSizeBytes()).isEqualTo(11L);
        assertThat(stats.getByVerificationStatus()).containsEntry("VERIFIED", 1L);
        assertThat(policy.getRetentionDays()).isEqualTo(365);
        assertThat(policy.getS3LifecycleRule()).containsEntry("id", "rule");
    }

    @Test
    void verifiesRestoreVerifyAndBatchWithAudit() {
        HttpServletRequest request = request("ADMIN");
        GovernanceArchiveVerificationResult verified = result("obj-1", "VERIFIED", true);
        GovernanceArchiveVerificationResult restored = result("obj-1", "VERIFIED", true);
        when(objectService.verify("obj-1")).thenReturn(verified);
        when(objectService.restoreVerify("obj-1")).thenReturn(restored);
        when(objectService.verifyBatch(10)).thenReturn(List.of(verified));

        GovernanceArchiveVerificationResponse verifyResponse = controller.verify("obj-1", request);
        GovernanceArchiveVerificationResponse restoreResponse = controller.restoreVerify("obj-1", request);
        List<GovernanceArchiveVerificationResponse> batch = controller.verifyBatch(10, request);

        assertThat(verifyResponse.getStatus()).isEqualTo("VERIFIED");
        assertThat(restoreResponse.isRestoreVerified()).isTrue();
        assertThat(batch).hasSize(1);
        verify(auditService).record(eq(request), eq("governance.archive_object.verify"),
                eq("GOVERNANCE_ARCHIVE_OBJECT"), eq("obj-1"), anyMap());
        verify(auditService).record(eq(request), eq("governance.archive_object.restore_verify"),
                eq("GOVERNANCE_ARCHIVE_OBJECT"), eq("obj-1"), anyMap());
        verify(auditService).record(eq(request), eq("governance.archive_object.verify_batch"),
                eq("GOVERNANCE_ARCHIVE_OBJECT"), eq("batch"), anyMap());
    }

    private GovernanceArchiveObjectEntity entity(String id) {
        LocalDateTime now = LocalDateTime.now();
        GovernanceArchiveObjectEntity entity = new GovernanceArchiveObjectEntity();
        entity.setId(id);
        entity.setSnapshotId("snap-1");
        entity.setTarget("LOCAL");
        entity.setLocation("/tmp/snap.json");
        entity.setObjectKey("snap.json");
        entity.setChecksumSha256("a".repeat(64));
        entity.setSizeBytes(11);
        entity.setVerificationStatus("VERIFIED");
        entity.setVerificationMethod("LOCAL_SHA256");
        entity.setVerificationCount(1);
        entity.setRestoreStatus("VERIFIED");
        entity.setRestoreVerificationCount(1);
        entity.setLifecyclePolicy("local-retain-365d");
        entity.setLifecycleRetentionDays(365);
        entity.setLifecycleExpiresAt(now.plusDays(365));
        entity.setArchivedAt(now);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        return entity;
    }

    private GovernanceArchiveVerificationResult result(String id, String status, boolean restoreVerified) {
        LocalDateTime now = LocalDateTime.now();
        return new GovernanceArchiveVerificationResult(id, "snap-1", "LOCAL", status,
                "UNVERIFIED", "a".repeat(64), "a".repeat(64), 11, 11, true, true,
                true, restoreVerified, restoreVerified ? "VERIFIED" : "FAILED", null, now);
    }

    private HttpServletRequest request(String role) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        UserEntity user = new UserEntity();
        user.setId("u-1");
        user.setUsername("test");
        user.setRole(role);
        when(request.getAttribute("relay.user")).thenReturn(user);
        return request;
    }
}

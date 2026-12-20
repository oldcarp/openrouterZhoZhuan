package com.openrouter.relay.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.governance.GovernanceReportSnapshotEntity;
import com.openrouter.relay.governance.GovernanceSnapshotDiff;
import com.openrouter.relay.governance.GovernanceSnapshotService;
import com.openrouter.relay.governance.GovernanceSnapshotVisualizer;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminGovernanceSnapshotControllerTest {

    private final GovernanceSnapshotService service = mock(GovernanceSnapshotService.class);
    private final GovernanceSnapshotVisualizer visualizer = mock(GovernanceSnapshotVisualizer.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminGovernanceSnapshotController controller =
            new AdminGovernanceSnapshotController(service, visualizer, auditService);

    @Test
    void rejectsNonAdminUser() {
        assertThatThrownBy(() -> controller.list(20, request("USER")))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminCreatesManualSnapshotAndRecordsAudit() {
        HttpServletRequest request = request("ADMIN");
        GovernanceReportSnapshotEntity snapshot = snapshot("snap-1", "LOCAL", "/tmp/snap-1.json");
        when(service.create("MANUAL")).thenReturn(snapshot);

        var response = controller.create(request);

        assertThat(response.getId()).isEqualTo("snap-1");
        assertThat(response.getArchiveStatus()).isEqualTo("ARCHIVED");
        assertThat(response.getPayload()).isNull();
        verify(auditService).record(eq(request), eq("governance.snapshot.create"),
                eq("GOVERNANCE_SNAPSHOT"), eq("snap-1"), anyMap());
    }

    @Test
    void servesDetailVisualizationAndDownload() throws Exception {
        HttpServletRequest request = request("ADMIN");
        GovernanceReportSnapshotEntity snapshot = snapshot("snap-1", "LOCAL", "/tmp/snap-1.json");
        when(service.get("snap-1")).thenReturn(snapshot);
        when(service.rawPayload(snapshot)).thenReturn(new ObjectMapper().readTree("{\"ok\":true}"));
        when(service.payload(snapshot)).thenReturn(null);
        when(visualizer.render(eq(snapshot), isNull())).thenReturn("<html>ok</html>");

        var detail = controller.get("snap-1", request);
        assertThat(detail.getPayload().path("ok").asBoolean()).isTrue();

        ResponseEntity<String> visual = controller.visualize("snap-1", request);
        assertThat(visual.getStatusCode().value()).isEqualTo(200);
        assertThat(visual.getHeaders().getContentType().toString()).startsWith("text/html");
        assertThat(visual.getHeaders().getFirst("Content-Security-Policy")).contains("default-src 'none'");
        assertThat(visual.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(visual.getBody()).isEqualTo("<html>ok</html>");

        ResponseEntity<byte[]> download = controller.download("snap-1", request);
        assertThat(download.getHeaders().getContentDisposition().getFilename())
                .isEqualTo("governance-snapshot-snap-1.json");
        assertThat(new String(download.getBody(), StandardCharsets.UTF_8)).contains("\"ok\":true");
    }

    @Test
    void retriesArchiveAuditsAndReturnsSnapshotDiff() {
        HttpServletRequest request = request("ADMIN");
        GovernanceReportSnapshotEntity archived = snapshot("snap-1", "S3", "s3://bucket/key.json");
        when(service.archive("snap-1")).thenReturn(archived);

        var response = controller.archive("snap-1", request);
        assertThat(response.getArchiveTarget()).isEqualTo("S3");
        verify(auditService).record(eq(request), eq("governance.snapshot.archive"),
                eq("GOVERNANCE_SNAPSHOT"), eq("snap-1"), anyMap());

        GovernanceSnapshotDiff diff = new GovernanceSnapshotDiff("snap-1", "snap-2",
                LocalDateTime.now().minusDays(1), LocalDateTime.now(), 14, 14,
                0, 10, 2, 5, 20, 15, List.of(new GovernanceSnapshotDiff.DatasetDelta(
                "audit", 100, 110, 10, 5, 7, 2, 365, 365, "active", "active")));
        when(service.diff("snap-1", "snap-2")).thenReturn(diff);
        assertThat(controller.diff("snap-1", "snap-2", request).totalRowsDelta()).isEqualTo(10);
    }

    private GovernanceReportSnapshotEntity snapshot(String id, String target, String location) {
        LocalDateTime now = LocalDateTime.now();
        GovernanceReportSnapshotEntity entity = new GovernanceReportSnapshotEntity();
        entity.setId(id);
        entity.setGeneratedAt(now);
        entity.setTriggerType("MANUAL");
        entity.setWindowDays(14);
        entity.setHorizonDays(7);
        entity.setHourlyDays(7);
        entity.setHourlyHorizonHours(24);
        entity.setDatasetCount(10);
        entity.setTotalRows(100);
        entity.setEligibleRows(5);
        entity.setArchiveStatus("ARCHIVED");
        entity.setArchiveTarget(target);
        entity.setArchiveLocation(location);
        entity.setPayloadHash("a".repeat(64));
        entity.setPayloadSizeBytes(1_000);
        entity.setPayloadJson("{\"ok\":true}");
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        return entity;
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
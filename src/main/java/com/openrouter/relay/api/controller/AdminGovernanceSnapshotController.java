package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.GovernanceSnapshotResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.governance.GovernanceReportSnapshotEntity;
import com.openrouter.relay.governance.GovernanceSnapshotDiff;
import com.openrouter.relay.governance.GovernanceSnapshotService;
import com.openrouter.relay.governance.GovernanceSnapshotVisualizer;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/governance/snapshots")
@RequiredArgsConstructor
public class AdminGovernanceSnapshotController {

    private final GovernanceSnapshotService snapshotService;
    private final GovernanceSnapshotVisualizer visualizer;
    private final ManagementAuditService auditService;

    @GetMapping
    public List<GovernanceSnapshotResponse> list(@RequestParam(required = false) Integer limit,
                                                 HttpServletRequest request) {
        requireAdmin(request);
        return snapshotService.list(limit).stream().map(GovernanceSnapshotResponse::summary).toList();
    }

    @PostMapping
    public GovernanceSnapshotResponse create(HttpServletRequest request) {
        requireAdmin(request);
        GovernanceReportSnapshotEntity snapshot = snapshotService.create("MANUAL");
        auditService.record(request, "governance.snapshot.create", "GOVERNANCE_SNAPSHOT",
                snapshot.getId(), auditDetails(snapshot));
        return GovernanceSnapshotResponse.summary(snapshot);
    }

    @GetMapping("/diff")
    public GovernanceSnapshotDiff diff(@RequestParam String from, @RequestParam String to,
                                       HttpServletRequest request) {
        requireAdmin(request);
        return snapshotService.diff(from, to);
    }

    @GetMapping("/{id}")
    public GovernanceSnapshotResponse get(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        GovernanceReportSnapshotEntity snapshot = snapshotService.get(id);
        return GovernanceSnapshotResponse.detail(snapshot, snapshotService.rawPayload(snapshot));
    }

    @GetMapping("/{id}/visualize")
    public ResponseEntity<String> visualize(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        GovernanceReportSnapshotEntity snapshot = snapshotService.get(id);
        String html = visualizer.render(snapshot, snapshotService.payload(snapshot));
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "html", StandardCharsets.UTF_8));
        headers.set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src data:");
        headers.set("X-Content-Type-Options", "nosniff");
        return new ResponseEntity<>(html, headers, HttpStatus.OK);
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        GovernanceReportSnapshotEntity snapshot = snapshotService.get(id);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("governance-snapshot-" + snapshot.getId() + ".json").build());
        return new ResponseEntity<>(snapshot.getPayloadJson().getBytes(StandardCharsets.UTF_8),
                headers, HttpStatus.OK);
    }

    @PostMapping("/{id}/archive")
    public GovernanceSnapshotResponse archive(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        GovernanceReportSnapshotEntity snapshot = snapshotService.archive(id);
        auditService.record(request, "governance.snapshot.archive", "GOVERNANCE_SNAPSHOT",
                snapshot.getId(), auditDetails(snapshot));
        return GovernanceSnapshotResponse.summary(snapshot);
    }

    private Map<String, Object> auditDetails(GovernanceReportSnapshotEntity snapshot) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("triggerType", snapshot.getTriggerType());
        details.put("datasetCount", snapshot.getDatasetCount());
        details.put("totalRows", snapshot.getTotalRows());
        details.put("eligibleRows", snapshot.getEligibleRows());
        details.put("archiveStatus", snapshot.getArchiveStatus());
        details.put("archiveTarget", snapshot.getArchiveTarget());
        details.put("archiveLocation", snapshot.getArchiveLocation());
        details.put("archiveError", snapshot.getArchiveError());
        details.put("payloadHash", snapshot.getPayloadHash());
        details.put("payloadSizeBytes", snapshot.getPayloadSizeBytes());
        return details;
    }

    private void requireAdmin(HttpServletRequest request) {
        Object attribute = request.getAttribute("relay.user");
        if (!(attribute instanceof UserEntity user)) {
            throw ApiException.unauthorized("未认证用户");
        }
        if (!"ADMIN".equalsIgnoreCase(user.getRole())) {
            throw ApiException.forbidden("需要管理员权限");
        }
    }
}
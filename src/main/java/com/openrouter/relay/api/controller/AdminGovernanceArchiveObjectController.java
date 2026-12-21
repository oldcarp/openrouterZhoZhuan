package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.GovernanceArchiveLifecyclePolicyResponse;
import com.openrouter.relay.api.dto.GovernanceArchiveObjectResponse;
import com.openrouter.relay.api.dto.GovernanceArchiveObjectStatsResponse;
import com.openrouter.relay.api.dto.GovernanceArchiveVerificationResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.governance.GovernanceArchiveObjectEntity;
import com.openrouter.relay.governance.GovernanceArchiveObjectService;
import com.openrouter.relay.governance.GovernanceArchiveVerificationResult;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/governance/archive-objects")
@RequiredArgsConstructor
public class AdminGovernanceArchiveObjectController {

    private final GovernanceArchiveObjectService objectService;
    private final ManagementAuditService auditService;

    @GetMapping
    public List<GovernanceArchiveObjectResponse> list(
            @RequestParam(required = false) String target,
            @RequestParam(required = false) String verificationStatus,
            @RequestParam(required = false) String restoreStatus,
            @RequestParam(required = false) String lifecycleState,
            @RequestParam(required = false) String snapshotId,
            @RequestParam(required = false) Integer limit,
            HttpServletRequest request) {
        requireAdmin(request);
        return objectService.list(target, verificationStatus, restoreStatus, lifecycleState,
                        snapshotId, limit).stream()
                .map(entity -> response(entity))
                .toList();
    }

    @GetMapping("/stats")
    public GovernanceArchiveObjectStatsResponse stats(HttpServletRequest request) {
        requireAdmin(request);
        return GovernanceArchiveObjectStatsResponse.from(objectService.stats());
    }

    @GetMapping("/lifecycle-policy")
    public GovernanceArchiveLifecyclePolicyResponse lifecyclePolicy(HttpServletRequest request) {
        requireAdmin(request);
        return GovernanceArchiveLifecyclePolicyResponse.from(objectService.lifecyclePolicy());
    }

    @GetMapping("/{id}")
    public GovernanceArchiveObjectResponse get(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        return response(objectService.get(id));
    }

    @PostMapping("/{id}/verify")
    public GovernanceArchiveVerificationResponse verify(@PathVariable String id,
                                                        HttpServletRequest request) {
        requireAdmin(request);
        GovernanceArchiveVerificationResult result = objectService.verify(id);
        auditService.record(request, "governance.archive_object.verify",
                "GOVERNANCE_ARCHIVE_OBJECT", result.objectId(), verificationDetails(result));
        return GovernanceArchiveVerificationResponse.from(result);
    }

    @PostMapping("/{id}/restore-verify")
    public GovernanceArchiveVerificationResponse restoreVerify(@PathVariable String id,
                                                               HttpServletRequest request) {
        requireAdmin(request);
        GovernanceArchiveVerificationResult result = objectService.restoreVerify(id);
        auditService.record(request, "governance.archive_object.restore_verify",
                "GOVERNANCE_ARCHIVE_OBJECT", result.objectId(), verificationDetails(result));
        return GovernanceArchiveVerificationResponse.from(result);
    }

    @PostMapping("/verify-batch")
    public List<GovernanceArchiveVerificationResponse> verifyBatch(
            @RequestParam(required = false) Integer limit,
            HttpServletRequest request) {
        requireAdmin(request);
        List<GovernanceArchiveVerificationResult> results = objectService.verifyBatch(limit);
        long healthy = results.stream().filter(GovernanceArchiveVerificationResult::healthy).count();
        long restoreHealthy = results.stream()
                .filter(item -> item.restoreRequested() && item.restoreVerified()).count();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("processed", results.size());
        details.put("healthy", healthy);
        details.put("failed", results.size() - healthy);
        details.put("restoreHealthy", restoreHealthy);
        auditService.record(request, "governance.archive_object.verify_batch",
                "GOVERNANCE_ARCHIVE_OBJECT", "batch", details);
        return results.stream().map(GovernanceArchiveVerificationResponse::from).toList();
    }

    private GovernanceArchiveObjectResponse response(GovernanceArchiveObjectEntity entity) {
        return GovernanceArchiveObjectResponse.from(entity, objectService.lifecycleStateFor(entity));
    }

    private Map<String, Object> verificationDetails(GovernanceArchiveVerificationResult result) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("snapshotId", result.snapshotId());
        details.put("target", result.target());
        details.put("status", result.status());
        details.put("previousStatus", result.previousStatus());
        details.put("checksumMatches", result.checksumMatches());
        details.put("sizeMatches", result.sizeMatches());
        details.put("restoreRequested", result.restoreRequested());
        details.put("restoreVerified", result.restoreVerified());
        details.put("restoreStatus", result.restoreStatus());
        details.put("error", result.error());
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
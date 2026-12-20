package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.GovernanceCleanupResponse;
import com.openrouter.relay.api.dto.GovernanceReportResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.governance.DataGovernanceService;
import com.openrouter.relay.governance.GovernanceCleanupResult;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/governance")
@RequiredArgsConstructor
public class AdminGovernanceController {

    private final DataGovernanceService governanceService;
    private final ManagementAuditService auditService;

    @GetMapping("/report")
    public GovernanceReportResponse report(HttpServletRequest request) {
        requireAdmin(request);
        return GovernanceReportResponse.from(governanceService.report());
    }

    @PostMapping("/cleanup")
    public GovernanceCleanupResponse cleanup(@RequestParam(defaultValue = "true") boolean dryRun,
                                             HttpServletRequest request) {
        requireAdmin(request);
        GovernanceCleanupResult result = governanceService.cleanup(dryRun);
        if (!dryRun) {
            Map<String, Object> details = new LinkedHashMap<>();
            for (GovernanceCleanupResult.DatasetCleanup dataset : result.datasets()) {
                details.put(dataset.dataset(), dataset.deletedRows());
            }
            auditService.record(request, "governance.cleanup", "DATA_GOVERNANCE", "retention", details);
        }
        return GovernanceCleanupResponse.from(result);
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
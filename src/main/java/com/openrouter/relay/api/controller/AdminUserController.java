package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.TenantAssignmentRequest;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.policy.PolicyService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/users")
@RequiredArgsConstructor
public class AdminUserController {

    private final PolicyService policyService;
    private final ManagementAuditService auditService;

    @PutMapping("/{userId}/tenant")
    public Map<String, Object> assignTenant(@PathVariable String userId,
                                            @Valid @RequestBody TenantAssignmentRequest body,
                                            HttpServletRequest request) {
        requireAdmin(request);
        UserEntity user = policyService.assignTenant(userId, body.getTenantId());
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("user_id", user.getId());
        response.put("tenant_id", user.getTenantId());
        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("tenantId", user.getTenantId());
        auditService.record(request, "user.tenant.update", "USER", user.getId(), auditDetails);
        return response;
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
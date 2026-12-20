package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.ManagementAuditPageResponse;
import com.openrouter.relay.api.dto.ManagementAuditResponse;
import com.openrouter.relay.audit.ManagementAuditEntity;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/v1/admin/audit")
@RequiredArgsConstructor
public class AdminAuditController {

    private final ManagementAuditService auditService;

    @GetMapping
    public ManagementAuditPageResponse list(@RequestParam(required = false) String actorUserId,
                                            @RequestParam(required = false) String action,
                                            @RequestParam(required = false) String targetType,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "20") int size,
                                            HttpServletRequest request) {
        requireAdmin(request);
        Page<ManagementAuditEntity> result = auditService.search(actorUserId, action, targetType, page, size);
        List<ManagementAuditResponse> items = result.getContent().stream()
                .map(entity -> ManagementAuditResponse.from(entity, auditService.details(entity)))
                .toList();
        return ManagementAuditPageResponse.builder()
                .page(result.getNumber())
                .size(result.getSize())
                .totalElements(result.getTotalElements())
                .totalPages(result.getTotalPages())
                .items(items)
                .build();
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
package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.AdminQuotaResponse;
import com.openrouter.relay.api.dto.QuotaAdjustmentRequest;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.quota.QuotaAdministrationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/quotas")
@RequiredArgsConstructor
public class AdminQuotaController {

    private final QuotaAdministrationService quotaService;
    private final ManagementAuditService auditService;

    @GetMapping("/{apiKeyId}")
    public AdminQuotaResponse get(@PathVariable String apiKeyId, HttpServletRequest request) {
        requireAdmin(request);
        return AdminQuotaResponse.from(quotaService.snapshot(apiKeyId));
    }

    @PutMapping("/{apiKeyId}")
    public AdminQuotaResponse adjust(@PathVariable String apiKeyId,
                                     @Valid @RequestBody QuotaAdjustmentRequest body,
                                     HttpServletRequest request) {
        requireAdmin(request);
        boolean resetToday = Boolean.TRUE.equals(body.getResetToday());
        QuotaAdministrationService.QuotaSnapshot snapshot = quotaService.adjust(
                apiKeyId, body.getDailyTokenLimit(), body.getRequestWindowLimit(), resetToday);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("dailyTokenLimit", body.getDailyTokenLimit());
        details.put("requestWindowLimit", body.getRequestWindowLimit());
        details.put("resetToday", resetToday);
        details.put("totalUsedTokens", snapshot.totalUsedTokens());
        details.put("totalRequests", snapshot.totalRequests());
        auditService.record(request, resetToday ? "quota.adjust.reset" : "quota.adjust",
                "API_KEY", apiKeyId, details);
        return AdminQuotaResponse.from(snapshot);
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
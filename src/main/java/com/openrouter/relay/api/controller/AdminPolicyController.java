package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.EffectivePolicyResponse;
import com.openrouter.relay.api.dto.PolicyRequest;
import com.openrouter.relay.api.dto.PolicyResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.policy.EffectivePolicy;
import com.openrouter.relay.policy.PolicyScope;
import com.openrouter.relay.policy.PolicyService;
import com.openrouter.relay.policy.PolicySpec;
import com.openrouter.relay.policy.RelayPolicyEntity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/policies")
@RequiredArgsConstructor
public class AdminPolicyController {

    private final PolicyService policyService;
    private final ManagementAuditService auditService;

    @GetMapping
    public List<PolicyResponse> list(HttpServletRequest request) {
        requireAdmin(request);
        return policyService.list().stream().map(PolicyResponse::from).toList();
    }

    @GetMapping("/effective/{apiKeyId}")
    public EffectivePolicyResponse effective(@PathVariable String apiKeyId, HttpServletRequest request) {
        requireAdmin(request);
        EffectivePolicy policy = policyService.effectivePolicyForAdmin(apiKeyId);
        return EffectivePolicyResponse.from(apiKeyId, policy);
    }

    @GetMapping("/{scopeType}/{scopeId}")
    public PolicyResponse get(@PathVariable String scopeType,
                              @PathVariable String scopeId,
                              HttpServletRequest request) {
        requireAdmin(request);
        RelayPolicyEntity entity = policyService.find(parseScope(scopeType), scopeId)
                .orElseThrow(() -> ApiException.notFound("策略不存在"));
        return PolicyResponse.from(entity);
    }

    @PutMapping("/{scopeType}/{scopeId}")
    public PolicyResponse upsert(@PathVariable String scopeType,
                                 @PathVariable String scopeId,
                                 @Valid @RequestBody PolicyRequest body,
                                 HttpServletRequest request) {
        requireAdmin(request);
        PolicySpec spec = new PolicySpec(body.getDailyTokenLimit(), body.getRequestWindowLimit(),
                body.getSchedulingPriorityLimit(), body.getSchedulingWeight(), body.getEnabled());
        PolicyScope scope = parseScope(scopeType);
        RelayPolicyEntity saved = policyService.upsert(scope, scopeId, spec);
        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("scopeType", saved.getScopeType().name());
        auditDetails.put("scopeId", saved.getScopeId());
        auditDetails.put("dailyTokenLimit", saved.getDailyTokenLimit());
        auditDetails.put("requestWindowLimit", saved.getRequestWindowLimit());
        auditDetails.put("schedulingPriorityLimit", saved.getSchedulingPriorityLimit());
        auditDetails.put("schedulingWeight", saved.getSchedulingWeight());
        auditDetails.put("enabled", saved.isEnabled());
        auditService.record(request, "policy.upsert", "POLICY", saved.getId(), auditDetails);
        return PolicyResponse.from(saved);
    }

    @DeleteMapping("/{scopeType}/{scopeId}")
    public Map<String, Object> delete(@PathVariable String scopeType,
                                      @PathVariable String scopeId,
                                      HttpServletRequest request) {
        requireAdmin(request);
        PolicyScope scope = parseScope(scopeType);
        policyService.delete(scope, scopeId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", true);
        result.put("scope_type", scope.name());
        result.put("scope_id", scope == PolicyScope.DEFAULT ? "*" : scopeId);
        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("scopeType", scope.name());
        auditDetails.put("scopeId", scope == PolicyScope.DEFAULT ? "*" : scopeId);
        auditService.record(request, "policy.delete", "POLICY",
                scope.name() + ":" + auditDetails.get("scopeId"), auditDetails);
        return result;
    }

    private PolicyScope parseScope(String value) {
        try {
            return PolicyScope.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException exception) {
            throw ApiException.badRequest("不支持的 scopeType");
        }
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
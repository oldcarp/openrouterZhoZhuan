package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.SchedulingExplainResponse;
import com.openrouter.relay.api.dto.SchedulingRuleResponse;
import com.openrouter.relay.api.dto.SchedulingRuleUpdateRequest;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.scheduler.ModelScheduler;
import com.openrouter.relay.scheduler.rule.SchedulingRuleConfiguration;
import com.openrouter.relay.scheduler.rule.SchedulingRuleService;
import com.openrouter.relay.scheduler.rule.SchedulingRuleSpec;
import com.openrouter.relay.scheduler.strategy.SchedulingExplanation;
import com.openrouter.relay.scheduler.strategy.SchedulingHints;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/scheduling")
@RequiredArgsConstructor
public class AdminSchedulingController {

    private final SchedulingRuleService ruleService;
    private final ModelScheduler modelScheduler;
    private final ManagementAuditService auditService;

    @GetMapping("/rules")
    public List<SchedulingRuleResponse> listRules(HttpServletRequest request) {
        requireAdmin(request);
        return ruleService.list().stream().map(SchedulingRuleResponse::from).toList();
    }

    @GetMapping("/rules/{name}")
    public SchedulingRuleResponse getRule(@PathVariable String name, HttpServletRequest request) {
        requireAdmin(request);
        return SchedulingRuleResponse.from(ruleService.get(name));
    }

    @PutMapping("/rules/{name}")
    public SchedulingRuleResponse updateRule(@PathVariable String name,
                                             @RequestBody SchedulingRuleUpdateRequest body,
                                             HttpServletRequest request) {
        requireAdmin(request);
        SchedulingRuleSpec spec = body == null ? null : new SchedulingRuleSpec(
                body.getBaseWeight(), body.getCanaryWeight(), body.getCanaryPercent(),
                body.getEnabled(), body.getDescription());
        SchedulingRuleConfiguration saved = ruleService.upsert(name, spec);
        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("name", saved.name());
        auditDetails.put("baseWeight", saved.baseWeight());
        auditDetails.put("canaryWeight", saved.canaryWeight());
        auditDetails.put("canaryPercent", saved.canaryPercent());
        auditDetails.put("enabled", saved.enabled());
        auditDetails.put("description", saved.description());
        auditService.record(request, "scheduling_rule.upsert", "SCHEDULING_RULE",
                saved.name(), auditDetails);
        return SchedulingRuleResponse.from(saved);
    }

    @DeleteMapping("/rules/{name}")
    public Map<String, Object> resetRule(@PathVariable String name, HttpServletRequest request) {
        requireAdmin(request);
        SchedulingRuleConfiguration reset = ruleService.reset(name);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reset", true);
        result.put("rule", SchedulingRuleResponse.from(reset));
        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("name", reset.name());
        auditDetails.put("baseWeight", reset.baseWeight());
        auditService.record(request, "scheduling_rule.reset", "SCHEDULING_RULE",
                reset.name(), auditDetails);
        return result;
    }

    @GetMapping("/explain")
    public SchedulingExplainResponse explain(
            @RequestParam(defaultValue = "text") String pool,
            @RequestParam(required = false) String apiKeyId,
            @RequestParam(defaultValue = "100") int tokenEstimate,
            @RequestParam(required = false) Integer requestedPriority,
            @RequestParam(required = false) Double requestedWeight,
            @RequestParam(defaultValue = "false") boolean tools,
            @RequestParam(defaultValue = "false") boolean streaming,
            @RequestParam(required = false) Integer maxOutputTokens,
            HttpServletRequest request) {
        requireAdmin(request);
        if (tokenEstimate < 1 || tokenEstimate > 10_000_000) {
            throw ApiException.badRequest("tokenEstimate 必须在 1 到 10000000 之间");
        }
        if (maxOutputTokens != null && maxOutputTokens < 0) {
            throw ApiException.badRequest("maxOutputTokens 不能小于 0");
        }
        if (requestedWeight != null && !Double.isFinite(requestedWeight)) {
            throw ApiException.badRequest("requestedWeight 必须是有限数值");
        }
        String keyId = apiKeyId == null || apiKeyId.isBlank() ? "preview" : apiKeyId.trim();
        SchedulingHints hints = new SchedulingHints(tools, streaming, maxOutputTokens);
        SchedulingExplanation explanation = modelScheduler.explainForRequest(
                pool.trim(), keyId, tokenEstimate, requestedPriority, requestedWeight, hints);
        return SchedulingExplainResponse.from(explanation);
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
package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.ModelCooldownRequest;
import com.openrouter.relay.api.dto.ModelDowngradeRequest;
import com.openrouter.relay.api.dto.ModelPriorityRequest;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/models")
@RequiredArgsConstructor
public class AdminModelController {

    private static final long DEFAULT_COOLDOWN_SECONDS = 1_800L;

    private final ModelRegistry modelRegistry;
    private final ManagementAuditService auditService;

    @GetMapping
    public List<ModelInfo> list(HttpServletRequest request) {
        requireAdmin(request);
        return modelRegistry.listAll();
    }

    @GetMapping("/detail")
    public ModelInfo detail(@RequestParam String modelId, HttpServletRequest request) {
        requireAdmin(request);
        return requireModel(modelId);
    }

    @PostMapping("/disable")
    public ModelInfo disable(@RequestParam String modelId, HttpServletRequest request) {
        requireAdmin(request);
        ModelInfo updated = modelRegistry.updateEnabled(modelId, false)
                .orElseThrow(() -> ApiException.notFound("模型不存在"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("enabled", false);
        auditService.record(request, "model.disable", "MODEL", modelId, details);
        return updated;
    }

    @PostMapping("/enable")
    public ModelInfo enable(@RequestParam String modelId, HttpServletRequest request) {
        requireAdmin(request);
        ModelInfo updated = modelRegistry.updateEnabled(modelId, true)
                .orElseThrow(() -> ApiException.notFound("模型不存在"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("enabled", true);
        auditService.record(request, "model.enable", "MODEL", modelId, details);
        return updated;
    }

    @PutMapping("/priority")
    public ModelInfo updatePriority(@RequestParam String modelId,
                                    @Valid @RequestBody ModelPriorityRequest body,
                                    HttpServletRequest request) {
        requireAdmin(request);
        ModelInfo current = requireModel(modelId);
        ModelInfo updated = modelRegistry.updatePriority(modelId, body.getPriority())
                .orElseThrow(() -> ApiException.notFound("模型不存在"));
        auditPriorityChange(request, modelId, current.getPriority(), updated.getPriority(), "manual_set");
        return updated;
    }

    @PostMapping("/downgrade")
    public ModelInfo downgrade(@RequestParam String modelId,
                               @Valid @RequestBody(required = false) ModelDowngradeRequest body,
                               HttpServletRequest request) {
        requireAdmin(request);
        ModelInfo current = requireModel(modelId);
        int target;
        if (body != null && body.getPriority() != null) {
            target = body.getPriority();
        } else {
            int delta = body == null || body.getDelta() == null ? 1 : body.getDelta();
            target = Math.min(99, parsePriority(current.getPriority()) + delta);
        }
        ModelInfo updated = modelRegistry.updatePriority(modelId, target)
                .orElseThrow(() -> ApiException.notFound("模型不存在"));
        auditPriorityChange(request, modelId, current.getPriority(), updated.getPriority(), "manual_downgrade");
        return updated;
    }

    @PostMapping("/cooldown")
    public ModelInfo setCooldown(@RequestParam String modelId,
                                 @Valid @RequestBody(required = false) ModelCooldownRequest body,
                                 HttpServletRequest request) {
        requireAdmin(request);
        requireModel(modelId);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime until;
        if (body != null && body.getUntil() != null) {
            if (!body.getUntil().isAfter(now)) {
                throw ApiException.badRequest("cooldown until 必须晚于当前时间");
            }
            until = body.getUntil();
        } else {
            long seconds = body == null || body.getDurationSeconds() == null
                    ? DEFAULT_COOLDOWN_SECONDS : body.getDurationSeconds();
            until = now.plusSeconds(seconds);
        }
        modelRegistry.updateRateLimit(modelId, until);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("rateLimitedUntil", until);
        auditService.record(request, "model.cooldown.set", "MODEL", modelId, details);
        return requireModel(modelId);
    }

    @DeleteMapping("/cooldown")
    public ModelInfo clearCooldown(@RequestParam String modelId, HttpServletRequest request) {
        requireAdmin(request);
        requireModel(modelId);
        modelRegistry.clearRateLimit(modelId);
        auditService.record(request, "model.cooldown.clear", "MODEL", modelId, Map.of());
        return requireModel(modelId);
    }

    private void auditPriorityChange(HttpServletRequest request, String modelId,
                                     String previousPriority, String newPriority, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("previousPriority", previousPriority);
        details.put("newPriority", newPriority);
        details.put("reason", reason);
        auditService.record(request, "model.priority.update", "MODEL", modelId, details);
    }

    private ModelInfo requireModel(String modelId) {
        return modelRegistry.find(modelId)
                .orElseThrow(() -> ApiException.notFound("模型不存在"));
    }

    private int parsePriority(String priority) {
        try {
            return Integer.parseInt(priority == null ? "99" : priority);
        } catch (NumberFormatException exception) {
            return 99;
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
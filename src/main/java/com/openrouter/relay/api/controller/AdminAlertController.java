package com.openrouter.relay.api.controller;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.metrics.AlertEvaluator;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/alerts")
@RequiredArgsConstructor
public class AdminAlertController {

    private final AlertEvaluator alertEvaluator;

    @GetMapping
    public Map<String, Object> list(HttpServletRequest request) {
        requireAdmin(request);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("last_evaluated_at", alertEvaluator.lastEvaluatedAtEpochMilli());
        response.put("alerts", alertEvaluator.statuses());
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
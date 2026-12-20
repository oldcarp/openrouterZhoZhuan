package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.CapacityReportResponse;
import com.openrouter.relay.capacity.CapacityAdvisorService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/admin/capacity")
@RequiredArgsConstructor
public class AdminCapacityController {

    private final CapacityAdvisorService capacityAdvisorService;

    @GetMapping("/report")
    public CapacityReportResponse report(@RequestParam(defaultValue = "7") int days,
                                         HttpServletRequest request) {
        requireAdmin(request);
        return CapacityReportResponse.from(capacityAdvisorService.report(days));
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
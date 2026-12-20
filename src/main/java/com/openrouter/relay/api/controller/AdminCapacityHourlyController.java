package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.CapacityHourlyResponse;
import com.openrouter.relay.capacity.CapacityHourlyService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/admin/capacity/hourly")
@RequiredArgsConstructor
public class AdminCapacityHourlyController {

    private final CapacityHourlyService hourlyService;

    @GetMapping
    public CapacityHourlyResponse report(@RequestParam(defaultValue = "7") int days,
                                         @RequestParam(required = false) Integer horizonHours,
                                         HttpServletRequest request) {
        requireAdmin(request);
        return CapacityHourlyResponse.from(hourlyService.report(days, horizonHours));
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
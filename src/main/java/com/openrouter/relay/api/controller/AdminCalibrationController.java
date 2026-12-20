package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.CalibrationReportResponse;
import com.openrouter.relay.calibration.ThresholdCalibrationService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/admin/calibration")
@RequiredArgsConstructor
public class AdminCalibrationController {

    private final ThresholdCalibrationService calibrationService;

    @GetMapping("/report")
    public CalibrationReportResponse report(@RequestParam(defaultValue = "7") int days,
                                            HttpServletRequest request) {
        requireAdmin(request);
        return CalibrationReportResponse.from(calibrationService.report(days));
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
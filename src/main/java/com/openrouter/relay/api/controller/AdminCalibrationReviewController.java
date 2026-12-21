package com.openrouter.relay.api.controller;

import com.openrouter.relay.calibration.CalibrationExperimentComparison;
import com.openrouter.relay.calibration.CalibrationExperimentReport;
import com.openrouter.relay.calibration.CalibrationExperimentReviewService;
import com.openrouter.relay.calibration.CalibrationExperimentService;
import com.openrouter.relay.calibration.CalibrationExperimentVisualizer;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/v1/admin/calibration/experiments")
@RequiredArgsConstructor
public class AdminCalibrationReviewController {

    private final CalibrationExperimentService experimentService;
    private final CalibrationExperimentReviewService reviewService;
    private final CalibrationExperimentVisualizer visualizer;

    @GetMapping("/compare")
    public CalibrationExperimentComparison compare(@RequestParam String from,
                                                    @RequestParam String to,
                                                    HttpServletRequest request) {
        requireAdmin(request);
        return reviewService.compare(from, to);
    }

    @GetMapping("/compare/visualize")
    public ResponseEntity<String> visualizeComparison(@RequestParam String from,
                                                       @RequestParam String to,
                                                       HttpServletRequest request) {
        requireAdmin(request);
        CalibrationExperimentComparison comparison = reviewService.compare(from, to);
        CalibrationExperimentReport fromReport = experimentService.get(from);
        CalibrationExperimentReport toReport = experimentService.get(to);
        return htmlResponse(visualizer.renderComparison(comparison, fromReport, toReport));
    }

    @GetMapping("/{id}/visualize")
    public ResponseEntity<String> visualize(@PathVariable String id, HttpServletRequest request) {
        requireAdmin(request);
        return htmlResponse(visualizer.render(experimentService.get(id)));
    }

    private ResponseEntity<String> htmlResponse(String html) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "html", StandardCharsets.UTF_8));
        headers.set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src data:");
        headers.set("X-Content-Type-Options", "nosniff");
        return new ResponseEntity<>(html, headers, HttpStatus.OK);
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
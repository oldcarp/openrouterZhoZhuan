package com.openrouter.relay.api.controller;

import com.openrouter.relay.calibration.CalibrationExperimentComparison;
import com.openrouter.relay.calibration.CalibrationExperimentMetrics;
import com.openrouter.relay.calibration.CalibrationExperimentReport;
import com.openrouter.relay.calibration.CalibrationExperimentReviewService;
import com.openrouter.relay.calibration.CalibrationExperimentService;
import com.openrouter.relay.calibration.CalibrationExperimentVisualizer;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminCalibrationReviewControllerTest {

    private final CalibrationExperimentService experimentService = mock(CalibrationExperimentService.class);
    private final CalibrationExperimentReviewService reviewService = mock(CalibrationExperimentReviewService.class);
    private final CalibrationExperimentVisualizer visualizer = mock(CalibrationExperimentVisualizer.class);
    private final AdminCalibrationReviewController controller =
            new AdminCalibrationReviewController(experimentService, reviewService, visualizer);

    @Test
    void rejectsNonAdminVisualization() {
        HttpServletRequest request = request("USER");
        assertThatThrownBy(() -> controller.visualize("exp-1", request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void rendersSingleExperimentHtmlWithCspHeaders() {
        HttpServletRequest request = request("ADMIN");
        CalibrationExperimentReport report = report("exp-1");
        when(experimentService.get("exp-1")).thenReturn(report);
        when(visualizer.render(report)).thenReturn("<!doctype html><html>review</html>");

        ResponseEntity<String> response = controller.visualize("exp-1", request);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString())
                .startsWith("text/html").contains("UTF-8");
        assertThat(response.getHeaders().getFirst("Content-Security-Policy"))
                .contains("default-src 'none'");
        assertThat(response.getBody()).contains("review");
    }

    @Test
    void delegatesComparisonJsonAndComparisonHtml() {
        HttpServletRequest request = request("ADMIN");
        CalibrationExperimentReport from = report("exp-a");
        CalibrationExperimentReport to = report("exp-b");
        CalibrationExperimentComparison comparison = new CalibrationExperimentComparison(
                "exp-a", "exp-b", "CANARY", "CANARY", "p", "p", "COMPLETED", "COMPLETED",
                "observation_completed", "observation_completed", true,
                delta(), delta(), delta(), effect(), effect());
        when(reviewService.compare("exp-a", "exp-b")).thenReturn(comparison);
        when(experimentService.get("exp-a")).thenReturn(from);
        when(experimentService.get("exp-b")).thenReturn(to);
        when(visualizer.renderComparison(comparison, from, to)).thenReturn("<html>compare</html>");

        assertThat(controller.compare("exp-a", "exp-b", request)).isSameAs(comparison);
        ResponseEntity<String> response = controller.visualizeComparison("exp-a", "exp-b", request);

        assertThat(response.getBody()).isEqualTo("<html>compare</html>");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        verify(visualizer).renderComparison(comparison, from, to);
    }

    private CalibrationExperimentComparison.VariantDelta delta() {
        return new CalibrationExperimentComparison.VariantDelta(0, 0, 0, 0, 0, 0, 0, 0);
    }

    private CalibrationExperimentComparison.EffectComparison effect() {
        return new CalibrationExperimentComparison.EffectComparison(false, 0, 0, 0, 0);
    }

    private CalibrationExperimentReport report(String id) {
        LocalDateTime now = LocalDateTime.now();
        return new CalibrationExperimentReport(id, "CANARY", "p", "traffic_performance",
                "1.0000", "1.5000", 10, 60, 5, "COMPLETED", "candidate_eligible_for_review",
                "test", false, "u-1", "", now, now, now.plusHours(1), now.plusHours(1), null,
                new CalibrationExperimentMetrics(null, null, null),
                new CalibrationExperimentReport.Guardrails(5, 0.05D, 0.03D, 0.2D, 0.1D, 1.5D),
                null, true, false);
    }

    private HttpServletRequest request(String role) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        UserEntity user = new UserEntity();
        user.setId("u-1");
        user.setUsername("test");
        user.setRole(role);
        when(request.getAttribute("relay.user")).thenReturn(user);
        return request;
    }
}

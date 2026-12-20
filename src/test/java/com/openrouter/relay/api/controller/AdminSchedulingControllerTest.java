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
import com.openrouter.relay.scheduler.strategy.RequestType;
import com.openrouter.relay.scheduler.strategy.SchedulingContext;
import com.openrouter.relay.scheduler.strategy.SchedulingExplanation;
import com.openrouter.relay.scheduler.strategy.SchedulingHints;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminSchedulingControllerTest {

    private final SchedulingRuleService ruleService = mock(SchedulingRuleService.class);
    private final ModelScheduler modelScheduler = mock(ModelScheduler.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminSchedulingController controller = new AdminSchedulingController(
            ruleService, modelScheduler, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request("USER");

        assertThatThrownBy(() -> controller.listRules(request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminUpdateMapsRequestAuditsAndReturnsEffectiveRule() {
        HttpServletRequest request = request("ADMIN");
        SchedulingRuleConfiguration saved = new SchedulingRuleConfiguration(
                "health", 2.0D, 4.0D, 6.0D, 25, true, true, "canary health",
                null, null);
        when(ruleService.upsert(eq("health"), any(SchedulingRuleSpec.class))).thenReturn(saved);
        SchedulingRuleUpdateRequest body = new SchedulingRuleUpdateRequest();
        body.setBaseWeight(4.0D);
        body.setCanaryWeight(6.0D);
        body.setCanaryPercent(25);
        body.setEnabled(true);
        body.setDescription("canary health");

        SchedulingRuleResponse response = controller.updateRule("health", body, request);

        ArgumentCaptor<SchedulingRuleSpec> spec = ArgumentCaptor.forClass(SchedulingRuleSpec.class);
        verify(ruleService).upsert(eq("health"), spec.capture());
        assertThat(spec.getValue()).isEqualTo(new SchedulingRuleSpec(4.0D, 6.0D, 25, true, "canary health"));
        assertThat(response.getBaseWeight()).isEqualTo(4.0D);
        assertThat(response.getCanaryWeight()).isEqualTo(6.0D);
        assertThat(response.getCanaryPercent()).isEqualTo(25);
        assertThat(response.isOverridden()).isTrue();
        verify(auditService).record(eq(request), eq("scheduling_rule.upsert"),
                eq("SCHEDULING_RULE"), eq("health"), anyMap());
    }

    @Test
    void adminExplainReturnsCandidateRuleBreakdown() {
        HttpServletRequest request = request("ADMIN");
        SchedulingContext context = new SchedulingContext(
                "text", "key-1", 100, 0, 1.0D, 1_000, RequestType.STANDARD);
        SchedulingExplanation explanation = new SchedulingExplanation(context, 2_500, "model-a", 2, 1,
                List.of(new SchedulingExplanation.CandidateEvaluation(
                        "model-a", true, null, 0, 0.25D, 100.0D, "0", 2_000L, true,
                        List.of(new SchedulingExplanation.RuleEvaluation(
                                "health", true, 0.0D, 0.0D, 2.0D, 1.0D, 1.0D, true, 0.0D)))));
        when(modelScheduler.explainForRequest(eq("text"), eq("key-1"), eq(100),
                isNull(), isNull(), any(SchedulingHints.class))).thenReturn(explanation);

        SchedulingExplainResponse response = controller.explain(
                "text", "key-1", 100, null, null, false, false, null, request);

        assertThat(response.getSelectedModel()).isEqualTo("model-a");
        assertThat(response.getCanaryBucket()).isEqualTo(2_500);
        assertThat(response.getEligibleCount()).isEqualTo(1);
        assertThat(response.getCandidates()).singleElement().satisfies(candidate -> {
            assertThat(candidate.getModelId()).isEqualTo("model-a");
            assertThat(candidate.getRules()).singleElement().satisfies(rule -> {
                assertThat(rule.getName()).isEqualTo("health");
                assertThat(rule.isCanaryApplied()).isTrue();
                assertThat(rule.getEffectiveWeight()).isEqualTo(1.0D);
            });
        });
    }

    @Test
    void explainValidatesTokenEstimate() {
        HttpServletRequest request = request("ADMIN");

        assertThatThrownBy(() -> controller.explain(
                "text", null, 0, null, null, false, false, null, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(400));
    }

    private HttpServletRequest request(String role) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("relay.user")).thenReturn(user(role));
        return request;
    }

    private UserEntity user(String role) {
        UserEntity user = new UserEntity();
        user.setId("u-1");
        user.setUsername("test");
        user.setRole(role);
        return user;
    }
}
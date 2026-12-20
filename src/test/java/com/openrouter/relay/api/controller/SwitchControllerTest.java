package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.SwitchRecordPageResponse;
import com.openrouter.relay.api.dto.SwitchStatsResponse;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.scheduler.fallback.SwitchAuditService;
import com.openrouter.relay.scheduler.fallback.SwitchQuery;
import com.openrouter.relay.scheduler.fallback.SwitchRecord;
import com.openrouter.relay.scheduler.fallback.SwitchStatistics;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SwitchControllerTest {

    private final SwitchAuditService auditService = mock(SwitchAuditService.class);
    private final SwitchController controller = new SwitchController(auditService);

    @Test
    void rejectsUnauthenticatedRequest() {
        HttpServletRequest request = mock(HttpServletRequest.class);

        assertThatThrownBy(() -> controller.list(request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(401));
    }

    @Test
    void regularUserLegacyListIsScopedToOwnUserId() {
        HttpServletRequest request = request(user("user-1", "USER"));
        when(auditService.list(any(), eq(1000))).thenReturn(List.of(record()));

        List<SwitchRecord> result = controller.list(request);

        assertThat(result).hasSize(1);
        ArgumentCaptor<SwitchQuery> captor = ArgumentCaptor.forClass(SwitchQuery.class);
        verify(auditService).list(captor.capture(), eq(1000));
        assertThat(captor.getValue().userId()).isEqualTo("user-1");
    }

    @Test
    void adminLegacyListCanSeeAllUsers() {
        HttpServletRequest request = request(user("admin-1", "ADMIN"));
        when(auditService.list(any(), eq(1000))).thenReturn(List.of());

        controller.list(request);

        ArgumentCaptor<SwitchQuery> captor = ArgumentCaptor.forClass(SwitchQuery.class);
        verify(auditService).list(captor.capture(), eq(1000));
        assertThat(captor.getValue().userId()).isNull();
    }

    @Test
    void regularUserPageAppliesFiltersAndOverridesRequestedUserId() {
        HttpServletRequest request = request(user("user-1", "USER"));
        SwitchRecord record = record();
        when(auditService.search(any(), eq(1), eq(200)))
                .thenReturn(new PageImpl<>(List.of(record), PageRequest.of(1, 200), 201));

        SwitchRecordPageResponse response = controller.page("session-1", "model-a", "model-b",
                "rate_limit", "success", "other-user", "key-1", 429,
                "2026-12-20T00:00:00", "2026-12-20T23:59:59", 1, 200, request);

        assertThat(response.getTotalElements()).isEqualTo(201);
        assertThat(response.getItems()).containsExactly(record);
        ArgumentCaptor<SwitchQuery> captor = ArgumentCaptor.forClass(SwitchQuery.class);
        verify(auditService).search(captor.capture(), eq(1), eq(200));
        SwitchQuery query = captor.getValue();
        assertThat(query.userId()).isEqualTo("user-1");
        assertThat(query.sessionId()).isEqualTo("session-1");
        assertThat(query.fromModel()).isEqualTo("model-a");
        assertThat(query.toModel()).isEqualTo("model-b");
        assertThat(query.reason()).isEqualTo("rate_limit");
        assertThat(query.apiKeyId()).isEqualTo("key-1");
        assertThat(query.upstreamStatus()).isEqualTo(429);
        assertThat(query.fromTime()).isEqualTo(LocalDateTime.of(2026, 12, 20, 0, 0));
        assertThat(query.toTime()).isEqualTo(LocalDateTime.of(2026, 12, 20, 23, 59, 59));
    }

    @Test
    void adminCanFilterByAnotherUserAndReadStatistics() {
        HttpServletRequest request = request(user("admin-1", "ADMIN"));
        LocalDateTime first = LocalDateTime.of(2026, 12, 20, 1, 0);
        LocalDateTime last = LocalDateTime.of(2026, 12, 20, 2, 0);
        when(auditService.stats(any())).thenReturn(new SwitchStatistics(
                3, 1, 1000, 333.333D, first, last,
                Map.of("rate_limit", 3L), Map.of("success", 3L),
                Map.of("model-a", 2L), Map.of("model-b", 3L), Map.of("429", 3L)));

        SwitchStatsResponse response = controller.stats(null, "model-a", null, "rate_limit",
                null, "other-user", "key-1", 429, null, null, request);

        assertThat(response.getTotal()).isEqualTo(3);
        assertThat(response.getTotalRetries()).isEqualTo(1);
        assertThat(response.getTotalBackoffMillis()).isEqualTo(1000);
        assertThat(response.getAverageBackoffMillis()).isEqualTo(333.333D);
        assertThat(response.getFirstSwitchAt()).isEqualTo(first);
        assertThat(response.getByReason()).containsEntry("rate_limit", 3L);
        ArgumentCaptor<SwitchQuery> captor = ArgumentCaptor.forClass(SwitchQuery.class);
        verify(auditService).stats(captor.capture());
        assertThat(captor.getValue().userId()).isEqualTo("other-user");
    }

    @Test
    void invalidTimeAndReversedRangeReturnBadRequest() {
        HttpServletRequest request = request(user("admin-1", "ADMIN"));

        assertThatThrownBy(() -> controller.stats(null, null, null, null, null,
                null, null, null, "not-a-time", null, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(400));
        assertThatThrownBy(() -> controller.stats(null, null, null, null, null,
                null, null, null, "2026-12-21T00:00:00", "2026-12-20T00:00:00", request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(400));
    }

    private SwitchRecord record() {
        return new SwitchRecord(1L, LocalDateTime.of(2026, 12, 20, 3, 0), "session-1",
                "model-a", "model-b", "rate_limit", "success", "user-1", "key-1",
                429, "rate_limited", "limited", 1000L, 1);
    }

    private HttpServletRequest request(UserEntity user) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("relay.user")).thenReturn(user);
        return request;
    }

    private UserEntity user(String id, String role) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setUsername(id);
        user.setRole(role);
        return user;
    }
}
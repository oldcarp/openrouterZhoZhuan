package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.OperationalEventRequest;
import com.openrouter.relay.api.dto.OperationalEventResponse;
import com.openrouter.relay.api.dto.OperationalEventSummaryResponse;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.operations.OperationalEventService;
import com.openrouter.relay.operations.OperationalEventSpec;
import com.openrouter.relay.operations.OperationalEventSummary;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminOperationsControllerTest {

    private final OperationalEventService service = mock(OperationalEventService.class);
    private final AdminOperationsController controller = new AdminOperationsController(service);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request("USER");
        assertThatThrownBy(() -> controller.summary(7, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminRecordsAndSummarizesEvents() {
        HttpServletRequest request = request("ADMIN");
        OperationalEventRequest body = new OperationalEventRequest();
        body.setEventType("backup-drill");
        body.setStatus("failed");
        body.setSource("host-a");
        body.setDetails(Map.of("exit", 2));
        com.openrouter.relay.operations.OperationalEventEntity entity =
                new com.openrouter.relay.operations.OperationalEventEntity();
        entity.setId(1L);
        entity.setEventType("backup-drill");
        entity.setStatus("failed");
        entity.setSource("host-a");
        entity.setDetailsJson("{\"exit\":2}");
        entity.setOccurredAt(LocalDateTime.now());
        entity.setRecordedAt(LocalDateTime.now());
        when(service.record(any(OperationalEventSpec.class))).thenReturn(entity);

        OperationalEventResponse response = controller.record(body, request);
        ArgumentCaptor<OperationalEventSpec> spec = ArgumentCaptor.forClass(OperationalEventSpec.class);
        verify(service).record(spec.capture());
        assertThat(spec.getValue().eventType()).isEqualTo("backup-drill");
        assertThat(response.getId()).isEqualTo(1L);
        assertThat(response.getStatus()).isEqualTo("failed");

        OperationalEventSummary summary = new OperationalEventSummary(7, 1, 0, 0, 1,
                Map.of("backup-drill", 1L), Map.of("failed", 1L),
                List.of(new OperationalEventSummary.TypeSummary("backup-drill", 1, 0, 0, 1)),
                LocalDateTime.now().minusMinutes(1), LocalDateTime.now());
        when(service.summary(7)).thenReturn(summary);
        OperationalEventSummaryResponse summaryResponse = controller.summary(7, request);
        assertThat(summaryResponse.getFailed()).isEqualTo(1);
        assertThat(summaryResponse.getTypeSummaries()).singleElement()
                .satisfies(type -> assertThat(type.getFailureRate()).isEqualTo(1.0D));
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
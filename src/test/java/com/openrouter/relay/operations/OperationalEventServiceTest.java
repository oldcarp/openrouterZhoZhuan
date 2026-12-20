package com.openrouter.relay.operations;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.exception.ApiException;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OperationalEventServiceTest {

    private final OperationalEventRepository repository = mock(OperationalEventRepository.class);
    private final OperationalEventService service = new OperationalEventService(repository, new ObjectMapper());

    @Test
    void recordsNormalizedEventAndRejectsInvalidInput() {
        AtomicLong id = new AtomicLong(1);
        when(repository.save(any(OperationalEventEntity.class))).thenAnswer(invocation -> {
            OperationalEventEntity entity = invocation.getArgument(0);
            entity.setId(id.getAndIncrement());
            return entity;
        });

        OperationalEventEntity saved = service.record(new OperationalEventSpec(
                "BACKUP-DRILL", "FAILED", "host-a", null, Map.of("exit", 2)));

        assertThat(saved.getId()).isEqualTo(1);
        assertThat(saved.getEventType()).isEqualTo("backup-drill");
        assertThat(saved.getStatus()).isEqualTo("failed");
        assertThat(saved.getDetailsJson()).contains("\"exit\":2");
        assertThat(saved.getOccurredAt()).isNotNull();

        assertThatThrownBy(() -> service.record(new OperationalEventSpec(
                "bad type", "success", null, null, null))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.record(new OperationalEventSpec(
                "inspection", "unknown", null, null, null))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.record(new OperationalEventSpec(
                "inspection", "success", null, LocalDateTime.now().plusHours(1), null))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.record(new OperationalEventSpec(
                "inspection", "success", null, null, Map.of("large", "x".repeat(20_000))))).isInstanceOf(ApiException.class);
    }

    @Test
    void summarizesEventsByStatusAndType() {
        LocalDateTime now = LocalDateTime.now();
        when(repository.findByOccurredAtGreaterThanEqualOrderByOccurredAtDesc(any())).thenReturn(List.of(
                event(3L, "inspection", "success", now.minusMinutes(1)),
                event(2L, "self-heal", "failed", now.minusMinutes(2)),
                event(1L, "inspection", "failed", now.minusMinutes(3))));

        OperationalEventSummary summary = service.summary(7);

        assertThat(summary.total()).isEqualTo(3);
        assertThat(summary.successes()).isEqualTo(1);
        assertThat(summary.failed()).isEqualTo(2);
        assertThat(summary.byType()).containsEntry("inspection", 2L).containsEntry("self-heal", 1L);
        assertThat(summary.byStatus()).containsEntry("success", 1L).containsEntry("failed", 2L);
        assertThat(summary.typeSummaries()).filteredOn(item -> "inspection".equals(item.eventType()))
                .singleElement().satisfies(type -> {
                    assertThat(type.total()).isEqualTo(2);
                    assertThat(type.failureRate()).isEqualTo(0.5D);
                });
    }

    private OperationalEventEntity event(Long id, String type, String status, LocalDateTime time) {
        OperationalEventEntity entity = new OperationalEventEntity();
        entity.setId(id);
        entity.setEventType(type);
        entity.setStatus(status);
        entity.setOccurredAt(time);
        entity.setRecordedAt(time);
        return entity;
    }
}
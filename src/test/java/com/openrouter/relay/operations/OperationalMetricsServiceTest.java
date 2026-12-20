package com.openrouter.relay.operations;

import com.openrouter.relay.config.RelayProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OperationalMetricsServiceTest {

    private final OperationalMetricsDailyRepository repository = mock(OperationalMetricsDailyRepository.class);
    private final Map<LocalDate, OperationalMetricsDailyEntity> stored = new LinkedHashMap<>();
    private OperationalMetricsService service;

    @BeforeEach
    void setUp() {
        when(repository.findByDate(any())).thenAnswer(invocation -> Optional.ofNullable(stored.get(invocation.getArgument(0))));
        when(repository.findByDateGreaterThanEqual(any())).thenAnswer(invocation -> new ArrayList<>(stored.values()));
        when(repository.save(any(OperationalMetricsDailyEntity.class))).thenAnswer(invocation -> {
            OperationalMetricsDailyEntity entity = invocation.getArgument(0);
            stored.put(entity.getDate(), entity);
            return entity;
        });
        service = new OperationalMetricsService(repository, new RelayProperties());
    }

    @Test
    void recordsAllOperationalCounters() {
        service.incrementEntryRequests();
        service.incrementEntryRequests();
        service.incrementRateLimited();
        service.incrementQueueRejected();
        service.recordChat(false);
        service.recordUpstreamAttempt(false);
        service.incrementSwitch();
        service.incrementRateLimitCooldown();
        service.incrementUpstreamBackoff();

        OperationalMetricsSummary summary = service.summary(7);
        assertThat(summary.entryRequests()).isEqualTo(2);
        assertThat(summary.rateLimited()).isEqualTo(1);
        assertThat(summary.queueRejected()).isEqualTo(1);
        assertThat(summary.chatRequests()).isEqualTo(1);
        assertThat(summary.chatFailures()).isEqualTo(1);
        assertThat(summary.upstreamAttempts()).isEqualTo(1);
        assertThat(summary.upstreamFailures()).isEqualTo(1);
        assertThat(summary.switches()).isEqualTo(1);
        assertThat(summary.cooldowns()).isEqualTo(1);
        assertThat(summary.backoffs()).isEqualTo(1);
    }

    @Test
    void aggregatesMultipleDaysAndDerivedRates() {
        OperationalMetricsDailyEntity yesterday = row(LocalDate.now().minusDays(1), 80, 20, 2, 100, 10, 50, 5, 25, 2, 3);
        OperationalMetricsDailyEntity today = row(LocalDate.now(), 20, 0, 0, 100, 0, 50, 0, 0, 1, 0);
        stored.put(yesterday.getDate(), yesterday);
        stored.put(today.getDate(), today);

        OperationalMetricsSummary summary = service.summary(7);
        assertThat(summary.entryRequests()).isEqualTo(100);
        assertThat(summary.rateLimited()).isEqualTo(20);
        assertThat(summary.entryRateLimitRate()).isEqualTo(0.2D);
        assertThat(summary.queueRejectionRate()).isCloseTo(2.0D / 102.0D, org.assertj.core.data.Offset.offset(0.0001D));
        assertThat(summary.switchRate()).isEqualTo(0.125D);
        assertThat(summary.upstream429Rate()).isEqualTo(0.03D);
    }

    private OperationalMetricsDailyEntity row(LocalDate date, long entry, long rateLimited, long queueRejected,
                                              long chatRequests, long chatFailures, long attempts, long failures,
                                              long switches, long cooldowns, long backoffs) {
        OperationalMetricsDailyEntity entity = new OperationalMetricsDailyEntity();
        entity.setId(date.toString());
        entity.setDate(date);
        entity.setEntryRequests(entry);
        entity.setRateLimited(rateLimited);
        entity.setQueueRejected(queueRejected);
        entity.setChatRequests(chatRequests);
        entity.setChatFailures(chatFailures);
        entity.setUpstreamAttempts(attempts);
        entity.setUpstreamFailures(failures);
        entity.setSwitches(switches);
        entity.setCooldowns(cooldowns);
        entity.setBackoffs(backoffs);
        return entity;
    }
}
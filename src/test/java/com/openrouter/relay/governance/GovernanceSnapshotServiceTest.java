package com.openrouter.relay.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.openrouter.relay.capacity.CapacityForecastReport;
import com.openrouter.relay.capacity.CapacityHourlyReport;
import com.openrouter.relay.capacity.CapacityHourlyService;
import com.openrouter.relay.config.RelayProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GovernanceSnapshotServiceTest {

    private final GovernanceReportSnapshotRepository repository = mock(GovernanceReportSnapshotRepository.class);
    private final DataGovernanceService governanceService = mock(DataGovernanceService.class);
    private final DataGovernanceTrendService trendService = mock(DataGovernanceTrendService.class);
    private final CapacityHourlyService hourlyService = mock(CapacityHourlyService.class);
    private final GovernanceSnapshotArchiveService archiveService = mock(GovernanceSnapshotArchiveService.class);
    private final RelayProperties properties = new RelayProperties();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-20T10:15:30Z"), ZoneOffset.UTC);
    private final Map<String, GovernanceReportSnapshotEntity> stored = new LinkedHashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private GovernanceSnapshotService service;

    @BeforeEach
    void setUp() {
        when(repository.saveAndFlush(any())).thenAnswer(invocation -> save(invocation.getArgument(0)));
        when(repository.save(any())).thenAnswer(invocation -> save(invocation.getArgument(0)));
        when(repository.findById(anyString())).thenAnswer(invocation ->
                Optional.ofNullable(stored.get(invocation.getArgument(0))));
        when(repository.findAllByOrderByGeneratedAtDesc()).thenAnswer(invocation -> {
            List<GovernanceReportSnapshotEntity> values = new ArrayList<>(stored.values());
            Collections.reverse(values);
            return values;
        });
        when(archiveService.archive(any(), anyString()))
                .thenReturn(new GovernanceSnapshotArchiveResult("ARCHIVED", "LOCAL", "/tmp/snapshot.json", null));
        service = new GovernanceSnapshotService(repository, governanceService, trendService, hourlyService,
                archiveService, objectMapper, properties, clock);
    }

    @Test
    void createsPersistedSnapshotPayloadHashSummaryAndArchivesIt() throws Exception {
        when(governanceService.report()).thenReturn(report(10, 2, 5));
        when(trendService.report(14, 7)).thenReturn(trend(7, 70));
        when(hourlyService.report(7, 24)).thenReturn(hourly(100));

        GovernanceReportSnapshotEntity snapshot = service.create("MANUAL");

        assertThat(snapshot.getId()).isNotBlank();
        assertThat(snapshot.getTriggerType()).isEqualTo("MANUAL");
        assertThat(snapshot.getDatasetCount()).isEqualTo(2);
        assertThat(snapshot.getTotalRows()).isEqualTo(15);
        assertThat(snapshot.getEligibleRows()).isEqualTo(2);
        assertThat(snapshot.getArchiveStatus()).isEqualTo("ARCHIVED");
        assertThat(snapshot.getArchiveLocation()).isEqualTo("/tmp/snapshot.json");
        assertThat(snapshot.getPayloadHash()).hasSize(64);
        assertThat(snapshot.getPayloadSizeBytes()).isGreaterThan(0);
        assertThat(snapshot.getPayloadJson())
                .contains("\"governanceReport\"")
                .contains("\"trendReport\"")
                .contains("\"hourlyCapacity\"");
        GovernanceSnapshotPayload payload = service.payload(snapshot);
        assertThat(payload.governanceReport().datasets()).hasSize(2);
        assertThat(payload.trendReport().currentPeriod().get(0).trafficAttempts()).isEqualTo(7);
        assertThat(payload.hourlyCapacity().totalAttempts()).isEqualTo(100);
        assertThat(service.rawPayload(snapshot).path("governanceReport").isObject()).isTrue();
    }

    @Test
    void recordsArchiveObjectIndexAfterSuccessfulArchive() {
        when(governanceService.report()).thenReturn(report(10, 2, 5));
        when(trendService.report(14, 7)).thenReturn(trend(7, 70));
        when(hourlyService.report(7, 24)).thenReturn(hourly(100));
        GovernanceArchiveObjectService indexService = mock(GovernanceArchiveObjectService.class);
        GovernanceSnapshotService indexedService = new GovernanceSnapshotService(repository,
                governanceService, trendService, hourlyService, archiveService, indexService,
                objectMapper, properties, clock);

        GovernanceReportSnapshotEntity snapshot = indexedService.create("MANUAL");

        verify(indexService).recordArchived(eq(snapshot), anyString(), any());
        assertThat(snapshot.getArchiveStatus()).isEqualTo("ARCHIVED");
    }

    @Test
    void keepsSnapshotWhenArchiveFailsAndRetryUpdatesArchiveStatus() {
        when(governanceService.report()).thenReturn(report(10, 2, 5));
        when(trendService.report(14, 7)).thenReturn(trend(7, 70));
        when(hourlyService.report(7, 24)).thenReturn(hourly(100));
        when(archiveService.archive(any(), anyString()))
                .thenReturn(new GovernanceSnapshotArchiveResult("FAILED", "LOCAL", null, "disk full"));

        GovernanceReportSnapshotEntity failed = service.create("SCHEDULED");

        assertThat(failed.getArchiveStatus()).isEqualTo("FAILED");
        assertThat(failed.getArchiveError()).isEqualTo("disk full");
        assertThat(failed.getPayloadJson()).isNotBlank();
        assertThat(stored).containsKey(failed.getId());

        when(archiveService.archive(any(), anyString()))
                .thenReturn(new GovernanceSnapshotArchiveResult("ARCHIVED", "LOCAL", "/tmp/retry.json", null));
        GovernanceReportSnapshotEntity retried = service.archive(failed.getId());
        assertThat(retried.getArchiveStatus()).isEqualTo("ARCHIVED");
        assertThat(retried.getArchiveLocation()).isEqualTo("/tmp/retry.json");
        assertThat(retried.getArchiveError()).isNull();
    }

    @Test
    void listsLimitedHistoryAndComparesTwoSnapshots() {
        when(governanceService.report()).thenReturn(report(10, 2, 5));
        when(trendService.report(14, 7)).thenReturn(trend(7, 70));
        when(hourlyService.report(7, 24)).thenReturn(hourly(100));
        GovernanceReportSnapshotEntity first = service.create("MANUAL");

        when(governanceService.report()).thenReturn(report(15, 4, 8));
        when(trendService.report(14, 7)).thenReturn(trend(9, 90));
        when(hourlyService.report(7, 24)).thenReturn(hourly(120));
        GovernanceReportSnapshotEntity second = service.create("MANUAL");

        assertThat(service.list(1)).hasSize(1);
        assertThat(service.list(100)).hasSize(2);

        GovernanceSnapshotDiff diff = service.diff(first.getId(), second.getId());

        assertThat(diff.totalRowsDelta()).isEqualTo(8);
        assertThat(diff.eligibleRowsDelta()).isEqualTo(2);
        assertThat(diff.datasetCountDelta()).isZero();
        assertThat(diff.trafficAttemptsDelta()).isEqualTo(2);
        assertThat(diff.trafficTokensDelta()).isEqualTo(20);
        assertThat(diff.hourlyAttemptsDelta()).isEqualTo(20);
        assertThat(diff.datasets()).filteredOn(item -> "audit".equals(item.dataset()))
                .singleElement().satisfies(item -> {
                    assertThat(item.fromTotalRows()).isEqualTo(10);
                    assertThat(item.toTotalRows()).isEqualTo(15);
                    assertThat(item.totalRowsDelta()).isEqualTo(5);
                    assertThat(item.eligibleRowsDelta()).isEqualTo(2);
                });
        assertThat(diff.datasets()).filteredOn(item -> "traffic".equals(item.dataset()))
                .singleElement().satisfies(item -> assertThat(item.totalRowsDelta()).isEqualTo(3));
    }

    private GovernanceReportSnapshotEntity save(GovernanceReportSnapshotEntity entity) {
        stored.put(entity.getId(), entity);
        return entity;
    }

    private GovernanceReport report(long auditTotal, long auditEligible, long trafficTotal) {
        LocalDateTime now = LocalDateTime.now(clock);
        return new GovernanceReport(now, List.of(
                new GovernanceReport.DatasetSnapshot("audit", "management_audit", 365, auditTotal, auditEligible,
                        "cutoff", "old", "new", "active"),
                new GovernanceReport.DatasetSnapshot("traffic", "model_traffic_daily", 90, trafficTotal, 0,
                        "cutoff", "old", "new", "active")),
                Map.of("policy.upsert", 1L), Map.of(), Map.of(),
                List.of(new GovernanceReport.TrafficModelSummary("model-a", trafficTotal, trafficTotal, 0,
                        0, trafficTotal * 10L, 10.0D)),
                1, 10, 1, 0, 0, null, null, Map.of());
    }

    private GovernanceTrendReport trend(long attempts, long tokens) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate date = now.toLocalDate();
        GovernanceTrendReport.DailyPoint point = new GovernanceTrendReport.DailyPoint(
                date, 1, 0, attempts, 0, 0, tokens, 1, 2, 0, 0, 0, 1, 0, 0);
        CapacityForecastReport forecast = new CapacityForecastReport(
                now, 14, 7, "medium", attempts, tokens, attempts, tokens, 0.0D, 0.0D,
                attempts, tokens, 0.0D, 4, 4, 4, "sufficient", List.of(), List.of(), List.of("note"));
        return new GovernanceTrendReport(now, 14, date.minusDays(13), date,
                List.of(point), List.of(point), List.of(), List.of(), forecast);
    }

    private CapacityHourlyReport hourly(long totalAttempts) {
        LocalDateTime now = LocalDateTime.now(clock);
        return new CapacityHourlyReport(now, 7, 24, "medium", totalAttempts, totalAttempts, 0, 0,
                0, 0, 1.0D, 0.0D, 0.0D, 100.0D, 10,
                now.minusHours(2), 10, 10, List.of(), List.of(), List.of(), List.of("note"));
    }
}
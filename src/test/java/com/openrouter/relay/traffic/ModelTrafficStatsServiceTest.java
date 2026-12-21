package com.openrouter.relay.traffic;

import com.openrouter.relay.config.RelayProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModelTrafficStatsServiceTest {

    private final ModelTrafficDailyRepository repository = mock(ModelTrafficDailyRepository.class);
    private final ModelTrafficHourlyRepository hourlyRepository = mock(ModelTrafficHourlyRepository.class);
    private final Map<String, ModelTrafficDailyEntity> stored = new LinkedHashMap<>();
    private final Map<String, ModelTrafficHourlyEntity> hourlyStored = new LinkedHashMap<>();
    private final RelayProperties properties = new RelayProperties();
    private ModelTrafficStatsService service;

    @BeforeEach
    void setUp() {
        properties.getTraffic().setCacheSeconds(60);
        properties.getTraffic().setMinSamples(2);
        properties.getTraffic().setLatencyTargetMillis(1_000);
        when(repository.findByDateGreaterThanEqual(any())).thenAnswer(invocation -> new ArrayList<>(stored.values()));
        when(repository.findByModelIdAndDate(any(), any())).thenAnswer(invocation ->
                Optional.ofNullable(stored.get(invocation.getArgument(0) + "|" + invocation.getArgument(1))));
        when(repository.save(any(ModelTrafficDailyEntity.class))).thenAnswer(invocation -> {
            ModelTrafficDailyEntity entity = invocation.getArgument(0);
            stored.put(entity.getModelId() + "|" + entity.getDate(), entity);
            return entity;
        });
        when(hourlyRepository.findByHourStartGreaterThanEqualOrderByHourStartAsc(any()))
                .thenAnswer(invocation -> new ArrayList<>(hourlyStored.values()));
        when(hourlyRepository.findByModelIdAndPoolAndRequestTypeAndHourStart(any(), any(), any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(hourlyStored.get(hourlyKey(
                        invocation.getArgument(0), invocation.getArgument(1),
                        invocation.getArgument(2), invocation.getArgument(3)))));
        when(hourlyRepository.save(any(ModelTrafficHourlyEntity.class))).thenAnswer(invocation -> {
            ModelTrafficHourlyEntity entity = invocation.getArgument(0);
            hourlyStored.put(hourlyKey(entity.getModelId(), entity.getPool(),
                    entity.getRequestType(), entity.getHourStart()), entity);
            return entity;
        });
        service = new ModelTrafficStatsService(repository, properties);
    }

    @Test
    void aggregatesDailyCountersAndLatency() {
        service.recordAttempt("model-a", true, 100L, null, null);
        service.recordAttempt("model-a", false, 300L, "rate_limited", 429);

        ModelTrafficProfile profile = service.profile("model-a");

        assertThat(profile.attempts()).isEqualTo(2);
        assertThat(profile.successes()).isEqualTo(1);
        assertThat(profile.failures()).isEqualTo(1);
        assertThat(profile.rateLimited()).isEqualTo(1);
        assertThat(profile.totalLatencyMillis()).isEqualTo(400);
        assertThat(profile.maxLatencyMillis()).isEqualTo(300);
        assertThat(profile.averageLatencyMillis()).isEqualTo(200.0D);
    }

    @Test
    void invalidatesCacheAfterRecordingNewAttempt() {
        assertThat(service.profile("model-b").attempts()).isZero();

        service.recordAttempt("model-b", true, 50L, null, null);

        assertThat(service.profile("model-b").attempts()).isEqualTo(1);
    }

    @Test
    void scoresObservedHealthyTrafficBetterThanFailureHeavyTraffic() {
        service.recordAttempt("good", true, 100L, null, null);
        service.recordAttempt("good", true, 100L, null, null);
        service.recordAttempt("bad", false, 900L, "rate_limited", 429);
        service.recordAttempt("bad", false, 900L, "rate_limited", 429);

        double goodScore = service.trafficScore("good");
        double badScore = service.trafficScore("bad");

        assertThat(service.trafficScore("unknown")).isEqualTo(0.5D);
        assertThat(goodScore).isLessThan(0.2D);
        assertThat(badScore).isGreaterThan(0.8D);
        assertThat(goodScore).isLessThan(badScore);
    }

    @Test
    void recordsHourlyDimensionAndAggregatesAcrossRequestTypes() {
        ModelTrafficStatsService hourlyService =
                new ModelTrafficStatsService(repository, null, hourlyRepository, properties);

        hourlyService.recordAttempt("model-a", true, 100L, null, null, "text", "STANDARD");
        hourlyService.recordAttempt("model-a", false, 300L, "rate_limited", 429, "text", "STANDARD");

        LocalDateTime hour = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS);
        assertThat(hourlyStored).hasSize(1);
        ModelTrafficHourlyEntity storedHourly = hourlyStored.values().iterator().next();
        assertThat(storedHourly.getHourStart()).isEqualTo(hour);
        assertThat(storedHourly.getAttempts()).isEqualTo(2);
        assertThat(storedHourly.getFailures()).isEqualTo(1);
        assertThat(storedHourly.getRateLimited()).isEqualTo(1);
        assertThat(storedHourly.getTotalLatencyMillis()).isEqualTo(400);

        ModelTrafficHourlyEntity tool = new ModelTrafficHourlyEntity();
        tool.setId("tool-hour");
        tool.setModelId("model-a");
        tool.setPool("text");
        tool.setRequestType("TOOL_CALL");
        tool.setHourStart(hour);
        tool.setAttempts(3);
        tool.setSuccesses(3);
        tool.setTotalLatencyMillis(300);
        hourlyStored.put(hourlyKey("model-a", "text", "TOOL_CALL", hour), tool);

        List<HourlyTrafficPoint> points = hourlyService.hourlyTraffic(1);

        assertThat(points).singleElement().satisfies(point -> {
            assertThat(point.hourStart()).isEqualTo(hour);
            assertThat(point.attempts()).isEqualTo(5);
            assertThat(point.successes()).isEqualTo(4);
            assertThat(point.failures()).isEqualTo(1);
            assertThat(point.rateLimited()).isEqualTo(1);
            assertThat(point.totalLatencyMillis()).isEqualTo(700);
        });
    }

    @Test
    void recordsHourlyTokensCostAndLatencyHistogramWithStreamingUsageUpdate() {
        ModelTrafficStatsService hourlyService =
                new ModelTrafficStatsService(repository, null, hourlyRepository, properties);

        hourlyService.recordAttemptWithUsage("model-usage", true, 120L, null, null,
                "text", "TOOL_CALL", 100L, 50L, 150L, 0.015D);
        hourlyService.recordAttempt("model-usage", false, 900L, "timeout", 504,
                "text", "TOOL_CALL");
        hourlyService.recordUsage("model-usage", "text", "TOOL_CALL",
                40L, 10L, 50L, 0.005D);

        ModelTrafficHourlyEntity stored = hourlyStored.values().iterator().next();
        assertThat(stored.getAttempts()).isEqualTo(2L);
        assertThat(stored.getPromptTokens()).isEqualTo(140L);
        assertThat(stored.getCompletionTokens()).isEqualTo(60L);
        assertThat(stored.getTotalTokens()).isEqualTo(200L);
        assertThat(stored.getUsageSamples()).isEqualTo(2L);
        assertThat(stored.getTotalCostUsd()).isBetween(0.0199D, 0.0201D);
        assertThat(stored.getLatencyLe250()).isEqualTo(1L);
        assertThat(stored.getLatencyLe1000()).isEqualTo(1L);

        List<HourlyTrafficPoint> points = hourlyService.hourlyTraffic(1);
        assertThat(points).singleElement().satisfies(point -> {
            assertThat(point.promptTokens()).isEqualTo(140L);
            assertThat(point.completionTokens()).isEqualTo(60L);
            assertThat(point.totalTokens()).isEqualTo(200L);
            assertThat(point.usageSamples()).isEqualTo(2L);
            assertThat(point.totalCostUsd()).isBetween(0.0199D, 0.0201D);
            assertThat(point.maxLatencyMillis()).isEqualTo(900L);
            assertThat(point.latencyHistogram().sampleCount()).isEqualTo(2L);
        });
    }

    @Test
    void trafficScoreFallsBackToNeutralWhenProfileStorageFails() {
        when(repository.findByDateGreaterThanEqual(any())).thenThrow(new IllegalStateException("db unavailable"));

        assertThat(service.trafficScore("model-error")).isEqualTo(0.5D);
    }

    private String hourlyKey(String modelId, String pool, String requestType, LocalDateTime hourStart) {
        return modelId + "|" + pool + "|" + requestType + "|" + hourStart;
    }
}

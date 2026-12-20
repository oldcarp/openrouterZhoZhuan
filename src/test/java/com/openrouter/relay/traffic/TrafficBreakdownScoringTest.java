package com.openrouter.relay.traffic;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.scheduler.strategy.RequestType;
import com.openrouter.relay.scheduler.strategy.SchedulingContext;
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

class TrafficBreakdownScoringTest {

    private final ModelTrafficDailyRepository aggregateRepository = mock(ModelTrafficDailyRepository.class);
    private final ModelTrafficBreakdownDailyRepository breakdownRepository =
            mock(ModelTrafficBreakdownDailyRepository.class);
    private final Map<String, ModelTrafficDailyEntity> aggregate = new LinkedHashMap<>();
    private final Map<String, ModelTrafficBreakdownDailyEntity> breakdown = new LinkedHashMap<>();
    private ModelTrafficStatsService service;

    @BeforeEach
    void setUp() {
        when(aggregateRepository.findByDateGreaterThanEqual(any()))
                .thenAnswer(invocation -> new ArrayList<>(aggregate.values()));
        when(aggregateRepository.findByModelIdAndDate(any(), any())).thenAnswer(invocation ->
                Optional.ofNullable(aggregate.get(invocation.getArgument(0) + "|" + invocation.getArgument(1))));
        when(aggregateRepository.save(any(ModelTrafficDailyEntity.class))).thenAnswer(invocation -> {
            ModelTrafficDailyEntity entity = invocation.getArgument(0);
            aggregate.put(entity.getModelId() + "|" + entity.getDate(), entity);
            return entity;
        });
        when(breakdownRepository.findByDateGreaterThanEqual(any()))
                .thenAnswer(invocation -> new ArrayList<>(breakdown.values()));
        when(breakdownRepository.findByModelIdAndPoolAndRequestTypeAndDate(any(), any(), any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(breakdown.get(key(
                        invocation.getArgument(0), invocation.getArgument(1),
                        invocation.getArgument(2), invocation.getArgument(3)))));
        when(breakdownRepository.save(any(ModelTrafficBreakdownDailyEntity.class))).thenAnswer(invocation -> {
            ModelTrafficBreakdownDailyEntity entity = invocation.getArgument(0);
            breakdown.put(key(entity.getModelId(), entity.getPool(), entity.getRequestType(), entity.getDate()), entity);
            return entity;
        });
        RelayProperties properties = new RelayProperties();
        properties.getTraffic().setCacheSeconds(0);
        properties.getTraffic().setMinSamples(2);
        service = new ModelTrafficStatsService(aggregateRepository, breakdownRepository, properties);
    }

    @Test
    void recordsDimensionProfilesAndScoresByRequestType() {
        service.recordAttempt("model-a", false, 100L, "rate_limited", 429, "text", "STANDARD");
        service.recordAttempt("model-a", false, 100L, "rate_limited", 429, "text", "STANDARD");
        service.recordAttempt("model-a", true, 50L, null, null, "text", "TOOL_CALL");
        service.recordAttempt("model-a", true, 50L, null, null, "text", "TOOL_CALL");

        SchedulingContext standard = new SchedulingContext(
                "text", "key", 100, 0, 1.0D, 100, RequestType.STANDARD);
        SchedulingContext tool = new SchedulingContext(
                "text", "key", 100, 0, 1.0D, 100, RequestType.TOOL_CALL);
        double standardScore = service.trafficScore("model-a", standard);
        double toolScore = service.trafficScore("model-a", tool);

        assertThat(service.breakdownProfiles(7, "text", "TOOL_CALL").get("model-a").attempts()).isEqualTo(2);
        assertThat(service.breakdownProfiles(7, "text", "TOOL_CALL").get("model-a").successRate()).isEqualTo(1.0D);
        assertThat(toolScore).isLessThan(standardScore);
        assertThat(standardScore).isGreaterThan(0.4D);
        assertThat(service.breakdownSummaries(7)).extracting(TrafficBreakdownSummary::requestType)
                .containsExactlyInAnyOrder("STANDARD", "TOOL_CALL");
        assertThat(service.dailyTraffic(7)).singleElement()
                .satisfies(point -> assertThat(point.attempts()).isEqualTo(4));
    }

    private String key(Object model, Object pool, Object type, Object date) {
        return model + "|" + pool + "|" + type + "|" + date;
    }
}
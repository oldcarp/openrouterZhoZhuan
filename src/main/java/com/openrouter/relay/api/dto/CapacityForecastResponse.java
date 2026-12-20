package com.openrouter.relay.api.dto;

import com.openrouter.relay.capacity.CapacityForecastReport;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
public class CapacityForecastResponse {
    private final LocalDateTime generatedAt;
    private final int historyDays;
    private final int horizonDays;
    private final String confidence;
    private final long historyAttempts;
    private final long historyTokens;
    private final double averageDailyAttempts;
    private final double averageDailyTokens;
    private final double dailyAttemptSlope;
    private final double dailyTokenSlope;
    private final long projectedAttempts;
    private final long projectedTokens;
    private final double projectedGrowthRate;
    private final int currentConcurrency;
    private final int recommendedConcurrency;
    private final int projectedConcurrency;
    private final String concurrencyRisk;
    private final List<ForecastDay> dailyForecast;
    private final List<Breakdown> breakdowns;
    private final List<String> notes;

    public static CapacityForecastResponse from(CapacityForecastReport report) {
        return CapacityForecastResponse.builder()
                .generatedAt(report.generatedAt())
                .historyDays(report.historyDays())
                .horizonDays(report.horizonDays())
                .confidence(report.confidence())
                .historyAttempts(report.historyAttempts())
                .historyTokens(report.historyTokens())
                .averageDailyAttempts(report.averageDailyAttempts())
                .averageDailyTokens(report.averageDailyTokens())
                .dailyAttemptSlope(report.dailyAttemptSlope())
                .dailyTokenSlope(report.dailyTokenSlope())
                .projectedAttempts(report.projectedAttempts())
                .projectedTokens(report.projectedTokens())
                .projectedGrowthRate(report.projectedGrowthRate())
                .currentConcurrency(report.currentConcurrency())
                .recommendedConcurrency(report.recommendedConcurrency())
                .projectedConcurrency(report.projectedConcurrency())
                .concurrencyRisk(report.concurrencyRisk())
                .dailyForecast(report.dailyForecast().stream().map(ForecastDay::from).toList())
                .breakdowns(report.breakdowns().stream().map(Breakdown::from).toList())
                .notes(report.notes())
                .build();
    }

    @Data
    @Builder
    public static class ForecastDay {
        private final int dayOffset;
        private final LocalDate date;
        private final long projectedAttempts;
        private final long projectedTokens;

        static ForecastDay from(CapacityForecastReport.ForecastDay day) {
            return ForecastDay.builder()
                    .dayOffset(day.dayOffset())
                    .date(day.date())
                    .projectedAttempts(day.projectedAttempts())
                    .projectedTokens(day.projectedTokens())
                    .build();
        }
    }

    @Data
    @Builder
    public static class Breakdown {
        private final String pool;
        private final String requestType;
        private final long attempts;
        private final double successRate;
        private final double rateLimitedRate;
        private final double averageLatencyMillis;
        private final double share;

        static Breakdown from(CapacityForecastReport.ForecastBreakdown item) {
            return Breakdown.builder()
                    .pool(item.pool())
                    .requestType(item.requestType())
                    .attempts(item.attempts())
                    .successRate(item.successRate())
                    .rateLimitedRate(item.rateLimitedRate())
                    .averageLatencyMillis(item.averageLatencyMillis())
                    .share(item.share())
                    .build();
        }
    }
}
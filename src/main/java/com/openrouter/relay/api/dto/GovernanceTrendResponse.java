package com.openrouter.relay.api.dto;

import com.openrouter.relay.governance.GovernanceTrendReport;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
public class GovernanceTrendResponse {
    private final LocalDateTime generatedAt;
    private final int days;
    private final LocalDate currentPeriodStart;
    private final LocalDate currentPeriodEnd;
    private final List<DailyPoint> currentPeriod;
    private final List<DailyPoint> previousPeriod;
    private final List<TrendComparison> comparisons;
    private final List<RetentionRecommendation> retentionRecommendations;
    private final CapacityForecastResponse capacityForecast;

    public static GovernanceTrendResponse from(GovernanceTrendReport report) {
        return GovernanceTrendResponse.builder()
                .generatedAt(report.generatedAt())
                .days(report.days())
                .currentPeriodStart(report.currentPeriodStart())
                .currentPeriodEnd(report.currentPeriodEnd())
                .currentPeriod(report.currentPeriod().stream().map(DailyPoint::from).toList())
                .previousPeriod(report.previousPeriod().stream().map(DailyPoint::from).toList())
                .comparisons(report.comparisons().stream().map(TrendComparison::from).toList())
                .retentionRecommendations(report.retentionRecommendations().stream()
                        .map(RetentionRecommendation::from).toList())
                .capacityForecast(CapacityForecastResponse.from(report.capacityForecast()))
                .build();
    }

    @Data
    @Builder
    public static class DailyPoint {
        private final LocalDate date;
        private final long auditCount;
        private final long switchCount;
        private final long trafficAttempts;
        private final long trafficFailures;
        private final long trafficRateLimited;
        private final long trafficTokens;
        private final long quotaRequests;
        private final long operationalRequests;
        private final long operationalFailures;
        private final long operationalQueueRejected;
        private final long operationalSwitches;
        private final long eventTotal;
        private final long eventFailed;
        private final long archivedCount;

        static DailyPoint from(GovernanceTrendReport.DailyPoint point) {
            return DailyPoint.builder()
                    .date(point.date()).auditCount(point.auditCount()).switchCount(point.switchCount())
                    .trafficAttempts(point.trafficAttempts()).trafficFailures(point.trafficFailures())
                    .trafficRateLimited(point.trafficRateLimited()).trafficTokens(point.trafficTokens())
                    .quotaRequests(point.quotaRequests()).operationalRequests(point.operationalRequests())
                    .operationalFailures(point.operationalFailures())
                    .operationalQueueRejected(point.operationalQueueRejected())
                    .operationalSwitches(point.operationalSwitches())
                    .eventTotal(point.eventTotal()).eventFailed(point.eventFailed())
                    .archivedCount(point.archivedCount())
                    .build();
        }
    }

    @Data
    @Builder
    public static class TrendComparison {
        private final String metric;
        private final long currentTotal;
        private final long previousTotal;
        private final double changeRate;
        private final String direction;

        static TrendComparison from(GovernanceTrendReport.TrendComparison comparison) {
            return TrendComparison.builder()
                    .metric(comparison.metric())
                    .currentTotal(comparison.currentTotal())
                    .previousTotal(comparison.previousTotal())
                    .changeRate(comparison.changeRate())
                    .direction(comparison.direction())
                    .build();
        }
    }

    @Data
    @Builder
    public static class RetentionRecommendation {
        private final String dataset;
        private final int currentRetentionDays;
        private final int recommendedRetentionDays;
        private final long totalRows;
        private final long eligibleRows;
        private final double eligibleShare;
        private final String action;
        private final String reason;
        private final String safetyNote;

        static RetentionRecommendation from(GovernanceTrendReport.RetentionRecommendation recommendation) {
            return RetentionRecommendation.builder()
                    .dataset(recommendation.dataset())
                    .currentRetentionDays(recommendation.currentRetentionDays())
                    .recommendedRetentionDays(recommendation.recommendedRetentionDays())
                    .totalRows(recommendation.totalRows())
                    .eligibleRows(recommendation.eligibleRows())
                    .eligibleShare(recommendation.eligibleShare())
                    .action(recommendation.action())
                    .reason(recommendation.reason())
                    .safetyNote(recommendation.safetyNote())
                    .build();
        }
    }
}
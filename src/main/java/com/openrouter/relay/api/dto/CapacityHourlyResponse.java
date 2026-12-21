package com.openrouter.relay.api.dto;

import com.openrouter.relay.capacity.CapacityHourlyReport;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
public class CapacityHourlyResponse {
    private final LocalDateTime generatedAt;
    private final int historyDays;
    private final int horizonHours;
    private final String confidence;
    private final long totalAttempts;
    private final long totalSuccesses;
    private final long totalFailures;
    private final long totalRateLimited;
    private final long totalRegionBlocked;
    private final long totalTimeouts;
    private final double successRate;
    private final double failureRate;
    private final double rateLimitRate;
    private final double averageLatencyMillis;
    private final long totalPromptTokens;
    private final long totalCompletionTokens;
    private final long totalTokens;
    private final long usageSamples;
    private final double totalCostUsd;
    private final double averageCostPerRequestUsd;
    private final double tokenCoverageRate;
    private final double latencyP50Millis;
    private final double latencyP90Millis;
    private final double latencyP95Millis;
    private final double latencyP99Millis;
    private final int observedHours;
    private final LocalDateTime peakHourStart;
    private final long peakHourlyAttempts;
    private final Integer peakHourOfDay;
    private final List<HourlyPoint> hourlySeries;
    private final List<TimeOfDayProfile> timeOfDayProfile;
    private final List<HourlyForecast> hourlyForecast;
    private final List<ForecastIntervalCalibration> intervalCalibrations;
    private final List<String> notes;

    public static CapacityHourlyResponse from(CapacityHourlyReport report) {
        return CapacityHourlyResponse.builder()
                .generatedAt(report.generatedAt())
                .historyDays(report.historyDays())
                .horizonHours(report.horizonHours())
                .confidence(report.confidence())
                .totalAttempts(report.totalAttempts())
                .totalSuccesses(report.totalSuccesses())
                .totalFailures(report.totalFailures())
                .totalRateLimited(report.totalRateLimited())
                .totalRegionBlocked(report.totalRegionBlocked())
                .totalTimeouts(report.totalTimeouts())
                .successRate(report.successRate())
                .failureRate(report.failureRate())
                .rateLimitRate(report.rateLimitRate())
                .averageLatencyMillis(report.averageLatencyMillis())
                .totalPromptTokens(report.totalPromptTokens())
                .totalCompletionTokens(report.totalCompletionTokens())
                .totalTokens(report.totalTokens())
                .usageSamples(report.usageSamples())
                .totalCostUsd(report.totalCostUsd())
                .averageCostPerRequestUsd(report.averageCostPerRequestUsd())
                .tokenCoverageRate(report.tokenCoverageRate())
                .latencyP50Millis(report.latencyP50Millis())
                .latencyP90Millis(report.latencyP90Millis())
                .latencyP95Millis(report.latencyP95Millis())
                .latencyP99Millis(report.latencyP99Millis())
                .observedHours(report.observedHours())
                .peakHourStart(report.peakHourStart())
                .peakHourlyAttempts(report.peakHourlyAttempts())
                .peakHourOfDay(report.peakHourOfDay())
                .hourlySeries(report.hourlySeries().stream().map(HourlyPoint::from).toList())
                .timeOfDayProfile(report.timeOfDayProfile().stream().map(TimeOfDayProfile::from).toList())
                .hourlyForecast(report.hourlyForecast().stream().map(HourlyForecast::from).toList())
                .intervalCalibrations(report.intervalCalibrations().stream()
                        .map(ForecastIntervalCalibration::from).toList())
                .notes(report.notes())
                .build();
    }

    @Data
    @Builder
    public static class HourlyPoint {
        private final LocalDateTime hourStart;
        private final long attempts;
        private final double successRate;
        private final double rateLimitRate;
        private final double averageLatencyMillis;
        private final long promptTokens;
        private final long completionTokens;
        private final long totalTokens;
        private final long usageSamples;
        private final double costUsd;
        private final double latencyP50Millis;
        private final double latencyP90Millis;
        private final double latencyP95Millis;
        private final double latencyP99Millis;

        static HourlyPoint from(CapacityHourlyReport.HourlyPoint point) {
            return HourlyPoint.builder()
                    .hourStart(point.hourStart())
                    .attempts(point.attempts())
                    .successRate(point.successRate())
                    .rateLimitRate(point.rateLimitRate())
                    .averageLatencyMillis(point.averageLatencyMillis())
                    .promptTokens(point.promptTokens())
                    .completionTokens(point.completionTokens())
                    .totalTokens(point.totalTokens())
                    .usageSamples(point.usageSamples())
                    .costUsd(point.costUsd())
                    .latencyP50Millis(point.latencyP50Millis())
                    .latencyP90Millis(point.latencyP90Millis())
                    .latencyP95Millis(point.latencyP95Millis())
                    .latencyP99Millis(point.latencyP99Millis())
                    .build();
        }
    }

    @Data
    @Builder
    public static class TimeOfDayProfile {
        private final int hourOfDay;
        private final int sampleCount;
        private final long totalAttempts;
        private final double averageAttempts;
        private final double standardDeviation;
        private final double successRate;
        private final double rateLimitRate;
        private final double averageLatencyMillis;
        private final long totalPromptTokens;
        private final long totalCompletionTokens;
        private final long totalTokens;
        private final long usageSamples;
        private final double averageTokens;
        private final double standardDeviationTokens;
        private final double totalCostUsd;
        private final double averageCostUsd;
        private final double standardDeviationCostUsd;
        private final double tokenCoverageRate;
        private final double latencyP50Millis;
        private final double latencyP90Millis;
        private final double latencyP95Millis;
        private final double latencyP99Millis;

        static TimeOfDayProfile from(CapacityHourlyReport.TimeOfDayProfile profile) {
            return TimeOfDayProfile.builder()
                    .hourOfDay(profile.hourOfDay())
                    .sampleCount(profile.sampleCount())
                    .totalAttempts(profile.totalAttempts())
                    .averageAttempts(profile.averageAttempts())
                    .standardDeviation(profile.standardDeviation())
                    .successRate(profile.successRate())
                    .rateLimitRate(profile.rateLimitRate())
                    .averageLatencyMillis(profile.averageLatencyMillis())
                    .totalPromptTokens(profile.totalPromptTokens())
                    .totalCompletionTokens(profile.totalCompletionTokens())
                    .totalTokens(profile.totalTokens())
                    .usageSamples(profile.usageSamples())
                    .averageTokens(profile.averageTokens())
                    .standardDeviationTokens(profile.standardDeviationTokens())
                    .totalCostUsd(profile.totalCostUsd())
                    .averageCostUsd(profile.averageCostUsd())
                    .standardDeviationCostUsd(profile.standardDeviationCostUsd())
                    .tokenCoverageRate(profile.tokenCoverageRate())
                    .latencyP50Millis(profile.latencyP50Millis())
                    .latencyP90Millis(profile.latencyP90Millis())
                    .latencyP95Millis(profile.latencyP95Millis())
                    .latencyP99Millis(profile.latencyP99Millis())
                    .build();
        }
    }

    @Data
    @Builder
    public static class HourlyForecast {
        private final int hourOffset;
        private final LocalDateTime hourStart;
        private final int hourOfDay;
        private final int sampleCount;
        private final long projectedAttempts;
        private final long lowerAttempts;
        private final long upperAttempts;
        private final double standardDeviation;
        private final String confidence;
        private final long projectedTokens;
        private final long lowerTokens;
        private final long upperTokens;
        private final double projectedCostUsd;
        private final double lowerCostUsd;
        private final double upperCostUsd;
        private final double intervalMultiplier;
        private final String intervalMethod;

        static HourlyForecast from(CapacityHourlyReport.HourlyForecast forecast) {
            return HourlyForecast.builder()
                    .hourOffset(forecast.hourOffset())
                    .hourStart(forecast.hourStart())
                    .hourOfDay(forecast.hourOfDay())
                    .sampleCount(forecast.sampleCount())
                    .projectedAttempts(forecast.projectedAttempts())
                    .lowerAttempts(forecast.lowerAttempts())
                    .upperAttempts(forecast.upperAttempts())
                    .standardDeviation(forecast.standardDeviation())
                    .confidence(forecast.confidence())
                    .projectedTokens(forecast.projectedTokens())
                    .lowerTokens(forecast.lowerTokens())
                    .upperTokens(forecast.upperTokens())
                    .projectedCostUsd(forecast.projectedCostUsd())
                    .lowerCostUsd(forecast.lowerCostUsd())
                    .upperCostUsd(forecast.upperCostUsd())
                    .intervalMultiplier(forecast.intervalMultiplier())
                    .intervalMethod(forecast.intervalMethod())
                    .build();
        }
    }

    @Data
    @Builder
    public static class ForecastIntervalCalibration {
        private final String metric;
        private final String method;
        private final double targetCoverage;
        private final double defaultZ;
        private final double calibratedZ;
        private final double intervalMultiplier;
        private final int historicalHours;
        private final int residualSamples;
        private final boolean calibrated;
        private final boolean widened;
        private final String note;

        static ForecastIntervalCalibration from(
                CapacityHourlyReport.ForecastIntervalCalibration calibration) {
            return ForecastIntervalCalibration.builder()
                    .metric(calibration.metric())
                    .method(calibration.method())
                    .targetCoverage(calibration.targetCoverage())
                    .defaultZ(calibration.defaultZ())
                    .calibratedZ(calibration.calibratedZ())
                    .intervalMultiplier(calibration.intervalMultiplier())
                    .historicalHours(calibration.historicalHours())
                    .residualSamples(calibration.residualSamples())
                    .calibrated(calibration.calibrated())
                    .widened(calibration.widened())
                    .note(calibration.note())
                    .build();
        }
    }
}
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
    private final int observedHours;
    private final LocalDateTime peakHourStart;
    private final long peakHourlyAttempts;
    private final Integer peakHourOfDay;
    private final List<HourlyPoint> hourlySeries;
    private final List<TimeOfDayProfile> timeOfDayProfile;
    private final List<HourlyForecast> hourlyForecast;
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
                .observedHours(report.observedHours())
                .peakHourStart(report.peakHourStart())
                .peakHourlyAttempts(report.peakHourlyAttempts())
                .peakHourOfDay(report.peakHourOfDay())
                .hourlySeries(report.hourlySeries().stream().map(HourlyPoint::from).toList())
                .timeOfDayProfile(report.timeOfDayProfile().stream().map(TimeOfDayProfile::from).toList())
                .hourlyForecast(report.hourlyForecast().stream().map(HourlyForecast::from).toList())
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

        static HourlyPoint from(CapacityHourlyReport.HourlyPoint point) {
            return HourlyPoint.builder()
                    .hourStart(point.hourStart())
                    .attempts(point.attempts())
                    .successRate(point.successRate())
                    .rateLimitRate(point.rateLimitRate())
                    .averageLatencyMillis(point.averageLatencyMillis())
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
                    .build();
        }
    }
}
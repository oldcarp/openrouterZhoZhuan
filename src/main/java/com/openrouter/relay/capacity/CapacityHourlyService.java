package com.openrouter.relay.capacity;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.traffic.HourlyTrafficPoint;
import com.openrouter.relay.traffic.ModelTrafficStatsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class CapacityHourlyService {

    private static final double Z_95 = 1.96D;

    private final ModelTrafficStatsService trafficStatsService;
    private final RelayProperties properties;
    private final Clock clock;

    @Autowired
    public CapacityHourlyService(ModelTrafficStatsService trafficStatsService, RelayProperties properties) {
        this(trafficStatsService, properties, Clock.systemDefaultZone());
    }

    CapacityHourlyService(ModelTrafficStatsService trafficStatsService, RelayProperties properties, Clock clock) {
        this.trafficStatsService = trafficStatsService;
        this.properties = properties;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public CapacityHourlyReport report(int requestedDays, Integer requestedHorizonHours) {
        RelayProperties.Capacity capacity = properties.getCapacity();
        int maxDays = Math.max(1, capacity.getHourlyHistoryMaxDays());
        if (requestedDays < 1 || requestedDays > maxDays) {
            throw ApiException.badRequest("days 必须在 1 到 " + maxDays + " 之间");
        }
        int defaultHorizon = Math.max(1, capacity.getHourlyForecastDefaultHorizonHours());
        int maxHorizon = Math.max(defaultHorizon, capacity.getHourlyForecastMaxHorizonHours());
        int horizonHours = requestedHorizonHours == null ? defaultHorizon : requestedHorizonHours;
        if (horizonHours < 1 || horizonHours > maxHorizon) {
            throw ApiException.badRequest("horizonHours 必须在 1 到 " + maxHorizon + " 之间");
        }

        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime currentHour = now.truncatedTo(ChronoUnit.HOURS);
        LocalDate today = now.toLocalDate();
        LocalDateTime start = today.minusDays(requestedDays - 1L).atStartOfDay();

        List<HourlyTrafficPoint> hourlyPoints = trafficStatsService.hourlyTraffic(requestedDays);
        Map<LocalDateTime, HourlyTrafficPoint> byHour = new HashMap<>();
        for (HourlyTrafficPoint point : hourlyPoints) {
            LocalDateTime hour = point.hourStart().truncatedTo(ChronoUnit.HOURS);
            byHour.merge(hour, point, HourlyTrafficPoint::plus);
        }

        HourAccumulator[] timeOfDay = new HourAccumulator[24];
        for (int hour = 0; hour < 24; hour++) {
            timeOfDay[hour] = new HourAccumulator(hour);
        }
        List<CapacityHourlyReport.HourlyPoint> series = new ArrayList<>();
        long totalAttempts = 0L, totalSuccesses = 0L, totalFailures = 0L;
        long totalRateLimited = 0L, totalRegionBlocked = 0L, totalTimeouts = 0L;
        long totalLatencyMillis = 0L;
        int observedHours = 0;
        LocalDateTime peakHourStart = null;
        long peakHourlyAttempts = 0L;
        LocalDateTime completedBefore = currentHour.minusHours(1);

        for (LocalDateTime hour = start; !hour.isAfter(currentHour); hour = hour.plusHours(1)) {
            HourlyTrafficPoint point = byHour.get(hour);
            long attempts = point == null ? 0L : point.attempts();
            long successes = point == null ? 0L : point.successes();
            long failures = point == null ? 0L : point.failures();
            long rateLimited = point == null ? 0L : point.rateLimited();
            long regionBlocked = point == null ? 0L : point.regionBlocked();
            long timeouts = point == null ? 0L : point.timeouts();
            long latencyMillis = point == null ? 0L : point.totalLatencyMillis();
            series.add(new CapacityHourlyReport.HourlyPoint(
                    hour, attempts, rate(successes, attempts), rate(rateLimited, attempts),
                    average(latencyMillis, attempts)));
            if (attempts > 0L) {
                observedHours++;
            }
            if (attempts > peakHourlyAttempts) {
                peakHourlyAttempts = attempts;
                peakHourStart = hour;
            }
            totalAttempts += attempts;
            totalSuccesses += successes;
            totalFailures += failures;
            totalRateLimited += rateLimited;
            totalRegionBlocked += regionBlocked;
            totalTimeouts += timeouts;
            totalLatencyMillis += latencyMillis;
            if (!hour.isAfter(completedBefore)) {
                timeOfDay[hour.getHour()].add(attempts, successes, failures, rateLimited, latencyMillis);
            }
        }

        List<CapacityHourlyReport.TimeOfDayProfile> profiles = new ArrayList<>(24);
        Integer peakHourOfDay = null;
        double peakAverage = 0.0D;
        for (HourAccumulator accumulator : timeOfDay) {
            CapacityHourlyReport.TimeOfDayProfile profile = accumulator.toProfile();
            profiles.add(profile);
            if (profile.totalAttempts() > 0L && profile.averageAttempts() > peakAverage) {
                peakAverage = profile.averageAttempts();
                peakHourOfDay = profile.hourOfDay();
            }
        }

        List<CapacityHourlyReport.HourlyForecast> forecast = new ArrayList<>(horizonHours);
        LocalDateTime nextHour = currentHour.plusHours(1);
        int minSamples = Math.max(1, properties.getTraffic().getMinSamples());
        for (int offset = 1; offset <= horizonHours; offset++) {
            LocalDateTime hourStart = nextHour.plusHours(offset - 1L);
            CapacityHourlyReport.TimeOfDayProfile profile = profiles.get(hourStart.getHour());
            int samples = profile.sampleCount();
            double mean = profile.averageAttempts();
            double variance = Math.max(profile.standardDeviation() * profile.standardDeviation(), mean);
            double margin = samples <= 0 ? 0.0D : Z_95 * Math.sqrt(variance * (1.0D + 1.0D / samples));
            long projected = nonNegativeCeil(mean);
            long lower = nonNegativeFloor(mean - margin);
            long upper = nonNegativeCeil(Math.max(mean + margin, projected));
            forecast.add(new CapacityHourlyReport.HourlyForecast(
                    offset, hourStart, hourStart.getHour(), samples, projected, lower, upper,
                    round4(profile.standardDeviation()),
                    pointConfidence(samples, profile.totalAttempts(), minSamples)));
        }

        String confidence = reportConfidence(totalAttempts, observedHours, requestedDays, minSamples);
        List<String> notes = new ArrayList<>();
        notes.add("based_on_hourly_aggregates_with_time_of_day_profile");
        notes.add("confidence_interval_is_approximate_normal_95_percent_prediction");
        notes.add("variance_floored_at_poisson_mean_for_sparse_counts");
        notes.add("current_partial_hour_excluded_from_time_of_day_profile");
        if (observedHours < 24) {
            notes.add("short_hourly_history_low_confidence");
        }
        if (requestedDays < 2) {
            notes.add("single_day_history_cannot_build_multi_day_time_of_day_profile");
        }
        if (hourlyPoints.isEmpty()) {
            notes.add("hourly_data_unavailable");
        }
        notes.add("hourly_tokens_not_forecast_due_to_daily_quota_granularity");

        return new CapacityHourlyReport(
                now, requestedDays, horizonHours, confidence,
                totalAttempts, totalSuccesses, totalFailures, totalRateLimited,
                totalRegionBlocked, totalTimeouts,
                rate(totalSuccesses, totalAttempts), rate(totalFailures, totalAttempts),
                rate(totalRateLimited, totalAttempts), average(totalLatencyMillis, totalAttempts),
                observedHours, peakHourlyAttempts > 0L ? peakHourStart : null, peakHourlyAttempts,
                peakHourOfDay, series, profiles, forecast, notes);
    }

    private String reportConfidence(long totalAttempts, int observedHours, int days, int minSamples) {
        int highRequiredHours = Math.min(72, Math.max(12, days * 12));
        if (totalAttempts < minSamples || observedHours < 12) {
            return "low";
        }
        if (totalAttempts >= (long) minSamples * 10L && observedHours >= highRequiredHours) {
            return "high";
        }
        return "medium";
    }

    private String pointConfidence(int samples, long totalAttempts, int minSamples) {
        if (samples < 2) {
            return "low";
        }
        if (samples < 5 || totalAttempts < minSamples) {
            return "medium";
        }
        return "high";
    }

    private double rate(long numerator, long denominator) {
        return denominator <= 0L ? 0.0D : round4((double) numerator / denominator);
    }

    private double average(long total, long denominator) {
        return denominator <= 0L ? 0.0D : round4((double) total / denominator);
    }

    private long nonNegativeCeil(double value) {
        if (!Double.isFinite(value) || value <= 0.0D) {
            return 0L;
        }
        return (long) Math.ceil(value);
    }

    private long nonNegativeFloor(double value) {
        if (!Double.isFinite(value) || value <= 0.0D) {
            return 0L;
        }
        return (long) Math.floor(value);
    }

    private double round4(double value) {
        if (!Double.isFinite(value)) {
            return 0.0D;
        }
        return Math.round(value * 10_000.0D) / 10_000.0D;
    }

    private static final class HourAccumulator {
        private final int hourOfDay;
        private int samples;
        private long attempts;
        private long successes;
        private long failures;
        private long rateLimited;
        private long totalLatencyMillis;
        private double sumAttempts;
        private double sumSquaresAttempts;

        private HourAccumulator(int hourOfDay) {
            this.hourOfDay = hourOfDay;
        }

        private void add(long attempts, long successes, long failures, long rateLimited, long latencyMillis) {
            samples++;
            this.attempts += attempts;
            this.successes += successes;
            this.failures += failures;
            this.rateLimited += rateLimited;
            this.totalLatencyMillis += latencyMillis;
            this.sumAttempts += attempts;
            this.sumSquaresAttempts += (double) attempts * attempts;
        }

        private CapacityHourlyReport.TimeOfDayProfile toProfile() {
            double average = samples == 0 ? 0.0D : sumAttempts / samples;
            double variance = samples <= 1 ? 0.0D
                    : Math.max(0.0D, (sumSquaresAttempts - samples * average * average) / (samples - 1));
            return new CapacityHourlyReport.TimeOfDayProfile(
                    hourOfDay,
                    samples,
                    attempts,
                    round4(average),
                    round4(Math.sqrt(variance)),
                    attempts == 0L ? 0.0D : round4((double) successes / attempts),
                    attempts == 0L ? 0.0D : round4((double) rateLimited / attempts),
                    attempts == 0L ? 0.0D : round4((double) totalLatencyMillis / attempts));
        }

        private static double round4(double value) {
            return Math.round(value * 10_000.0D) / 10_000.0D;
        }
    }
}
package com.openrouter.relay.capacity;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.traffic.HourlyLatencyHistogram;
import com.openrouter.relay.traffic.HourlyTrafficPoint;
import com.openrouter.relay.traffic.ModelTrafficStatsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class CapacityHourlyService {

    private static final double Z_95 = 1.96D;
    private static final double TARGET_COVERAGE = 0.95D;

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
        long totalLatencyMillis = 0L, maxLatencyMillis = 0L;
        long totalPromptTokens = 0L, totalCompletionTokens = 0L, totalTokens = 0L, usageSamples = 0L;
        double totalCostUsd = 0.0D;
        HourlyLatencyHistogram totalHistogram = HourlyLatencyHistogram.EMPTY;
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
            long hourMaxLatency = point == null ? 0L : point.maxLatencyMillis();
            long promptTokens = point == null ? 0L : point.promptTokens();
            long completionTokens = point == null ? 0L : point.completionTokens();
            long tokens = point == null ? 0L : point.totalTokens();
            long hourUsageSamples = point == null ? 0L : point.usageSamples();
            double costUsd = point == null ? 0.0D : point.totalCostUsd();
            HourlyLatencyHistogram histogram = point == null
                    ? HourlyLatencyHistogram.EMPTY : point.latencyHistogram();
            series.add(new CapacityHourlyReport.HourlyPoint(
                    hour, attempts, rate(successes, attempts), rate(rateLimited, attempts),
                    average(latencyMillis, attempts), promptTokens, completionTokens, tokens,
                    hourUsageSamples, round8(costUsd),
                    percentile(histogram, 50.0D, hourMaxLatency), percentile(histogram, 90.0D, hourMaxLatency),
                    percentile(histogram, 95.0D, hourMaxLatency), percentile(histogram, 99.0D, hourMaxLatency)));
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
            maxLatencyMillis = Math.max(maxLatencyMillis, hourMaxLatency);
            totalPromptTokens += promptTokens;
            totalCompletionTokens += completionTokens;
            totalTokens += tokens;
            usageSamples += hourUsageSamples;
            totalCostUsd += costUsd;
            totalHistogram = totalHistogram.plus(histogram);
            if (!hour.isAfter(completedBefore)) {
                timeOfDay[hour.getHour()].add(point);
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

        int minCalibrationSamples = Math.max(2, capacity.getHourlyForecastCalibrationMinSamples());
        double maxZ = Math.max(Z_95, capacity.getHourlyForecastMaxZ());
        MetricCalibration attemptsCalibration = calibrate("attempts", values(timeOfDay, Metric.ATTEMPTS),
                true, minCalibrationSamples, maxZ);
        MetricCalibration tokensCalibration = calibrate("tokens", values(timeOfDay, Metric.TOKENS),
                true, minCalibrationSamples, maxZ);
        MetricCalibration costCalibration = calibrate("cost", values(timeOfDay, Metric.COST),
                false, minCalibrationSamples, maxZ);
        List<CapacityHourlyReport.ForecastIntervalCalibration> calibrations = List.of(
                attemptsCalibration.toReport(), tokensCalibration.toReport(), costCalibration.toReport());

        List<CapacityHourlyReport.HourlyForecast> forecast = new ArrayList<>(horizonHours);
        LocalDateTime nextHour = currentHour.plusHours(1);
        int minSamples = Math.max(1, properties.getTraffic().getMinSamples());
        for (int offset = 1; offset <= horizonHours; offset++) {
            LocalDateTime hourStart = nextHour.plusHours(offset - 1L);
            CapacityHourlyReport.TimeOfDayProfile profile = profiles.get(hourStart.getHour());
            int samples = profile.sampleCount();
            double mean = profile.averageAttempts();
            double variance = Math.max(profile.standardDeviation() * profile.standardDeviation(), mean);
            double margin = intervalMargin(attemptsCalibration.z, variance, samples);
            long projected = nonNegativeCeil(mean);
            long lower = nonNegativeFloor(mean - margin);
            long upper = nonNegativeCeil(Math.max(mean + margin, projected));

            double tokenMean = profile.averageTokens();
            double tokenVariance = Math.max(profile.standardDeviationTokens()
                    * profile.standardDeviationTokens(), tokenMean);
            double tokenMargin = intervalMargin(tokensCalibration.z, tokenVariance, samples);
            long projectedTokens = nonNegativeCeil(tokenMean);
            long lowerTokens = nonNegativeFloor(tokenMean - tokenMargin);
            long upperTokens = nonNegativeCeil(Math.max(tokenMean + tokenMargin, projectedTokens));

            double costMean = profile.averageCostUsd();
            double costVariance = profile.standardDeviationCostUsd() * profile.standardDeviationCostUsd();
            double costMargin = intervalMargin(costCalibration.z, costVariance, samples);
            double projectedCost = nonNegativeRound8(costMean);
            double lowerCost = nonNegativeRound8(costMean - costMargin);
            double upperCost = nonNegativeRound8(Math.max(costMean + costMargin, projectedCost));

            forecast.add(new CapacityHourlyReport.HourlyForecast(
                    offset, hourStart, hourStart.getHour(), samples, projected, lower, upper,
                    round4(profile.standardDeviation()),
                    pointConfidence(samples, profile.totalAttempts(), minSamples),
                    projectedTokens, lowerTokens, upperTokens, projectedCost, lowerCost, upperCost,
                    attemptsCalibration.multiplier, attemptsCalibration.method));
        }

        String confidence = reportConfidence(totalAttempts, observedHours, requestedDays, minSamples);
        List<String> notes = new ArrayList<>();
        notes.add("based_on_hourly_aggregates_with_time_of_day_profile");
        notes.add("confidence_interval_is_approximate_normal_95_percent_prediction");
        notes.add("interval_calibrated_from_leave_one_out_historical_residuals");
        notes.add("variance_floored_at_poisson_mean_for_sparse_counts");
        notes.add("current_partial_hour_excluded_from_time_of_day_profile");
        notes.add("token_and_cost_forecast_from_hourly_usage");
        notes.add("cost_is_estimated_from_model_pricing_at_recording_time");
        notes.add("latency_percentiles_approximated_from_fixed_histogram_buckets");
        if (attemptsCalibration.calibrated) {
            notes.add("forecast_interval_empirical_calibration_applied");
        } else {
            notes.add("insufficient_residual_samples_for_interval_calibration");
        }
        if (usageSamples < totalAttempts) {
            notes.add("token_usage_samples_missing_or_partial");
        }
        if (observedHours < 24) {
            notes.add("short_hourly_history_low_confidence");
        }
        if (requestedDays < 2) {
            notes.add("single_day_history_cannot_build_multi_day_time_of_day_profile");
        }
        if (hourlyPoints.isEmpty()) {
            notes.add("hourly_data_unavailable");
        }

        return new CapacityHourlyReport(
                now, requestedDays, horizonHours, confidence,
                totalAttempts, totalSuccesses, totalFailures, totalRateLimited,
                totalRegionBlocked, totalTimeouts,
                rate(totalSuccesses, totalAttempts), rate(totalFailures, totalAttempts),
                rate(totalRateLimited, totalAttempts), average(totalLatencyMillis, totalAttempts),
                observedHours, peakHourlyAttempts > 0L ? peakHourStart : null, peakHourlyAttempts,
                peakHourOfDay, series, profiles, forecast, notes,
                totalPromptTokens, totalCompletionTokens, totalTokens, usageSamples,
                round8(totalCostUsd), averageCost(totalCostUsd, totalAttempts),
                rate(usageSamples, totalAttempts), percentile(totalHistogram, 50.0D, maxLatencyMillis),
                percentile(totalHistogram, 90.0D, maxLatencyMillis),
                percentile(totalHistogram, 95.0D, maxLatencyMillis),
                percentile(totalHistogram, 99.0D, maxLatencyMillis), calibrations);
    }
    private List<List<Double>> values(HourAccumulator[] accumulators, Metric metric) {
        List<List<Double>> groups = new ArrayList<>(accumulators.length);
        for (HourAccumulator accumulator : accumulators) {
            groups.add(accumulator.values(metric));
        }
        return groups;
    }

    private MetricCalibration calibrate(String metric, List<List<Double>> groups, boolean poissonFloor,
                                        int minResidualSamples, double maxZ) {
        List<Double> residuals = new ArrayList<>();
        int historicalHours = 0;
        for (List<Double> values : groups) {
            int n = values.size();
            if (n == 0) {
                continue;
            }
            double sum = 0.0D;
            double sumSquares = 0.0D;
            for (Double value : values) {
                sum += value;
                sumSquares += value * value;
            }
            if (sum <= 0.0D) {
                continue;
            }
            historicalHours += n;
            if (n < 2) {
                continue;
            }
            double mean = sum / n;
            double groupVariance = n <= 1 ? 0.0D
                    : Math.max(0.0D, (sumSquares - n * mean * mean) / (n - 1));
            for (int index = 0; index < n; index++) {
                double actual = values.get(index);
                double looMean = (sum - actual) / (n - 1);
                double looVariance;
                if (n >= 3) {
                    double without = sumSquares - actual * actual;
                    looVariance = Math.max(0.0D,
                            (without - (n - 1) * looMean * looMean) / (n - 2));
                } else {
                    looVariance = groupVariance;
                }
                if (poissonFloor) {
                    looVariance = Math.max(looVariance, Math.max(0.0D, looMean));
                }
                double scale = Math.sqrt(looVariance * (1.0D + 1.0D / (n - 1)));
                double residual;
                if (scale <= 1.0E-12D) {
                    residual = Math.abs(actual - looMean) <= 1.0E-12D ? 0.0D : maxZ;
                } else {
                    residual = Math.abs(actual - looMean) / scale;
                }
                residuals.add(residual);
            }
        }
        if (residuals.size() < minResidualSamples) {
            return new MetricCalibration(metric, Z_95, 1.0D,
                    "normal_95_default_insufficient_residuals", historicalHours,
                    residuals.size(), false, false,
                    "insufficient_loo_residual_samples_using_default_normal_interval");
        }
        Collections.sort(residuals);
        int index = Math.max(0, Math.min(residuals.size() - 1,
                (int) Math.ceil(TARGET_COVERAGE * residuals.size()) - 1));
        double empiricalZ = residuals.get(index);
        double calibratedZ = Math.min(maxZ, Math.max(Z_95, empiricalZ));
        boolean widened = calibratedZ > Z_95 + 1.0E-9D;
        return new MetricCalibration(metric, calibratedZ, calibratedZ / Z_95,
                "empirical_loo_residual_q95", historicalHours, residuals.size(), true, widened,
                widened ? "empirical_dispersion_widened_interval"
                        : "empirical_residuals_in_standard_normal_range");
    }

    private double intervalMargin(double z, double variance, int samples) {
        if (samples <= 0 || variance <= 0.0D) {
            return 0.0D;
        }
        return z * Math.sqrt(variance * (1.0D + 1.0D / samples));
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

    private double averageCost(double totalCostUsd, long attempts) {
        return attempts <= 0L ? 0.0D : round8(totalCostUsd / attempts);
    }

    private double percentile(HourlyLatencyHistogram histogram, double percentile, long maxLatencyMillis) {
        return histogram == null ? 0.0D : (double) histogram.percentile(percentile, maxLatencyMillis);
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

    private double nonNegativeRound8(double value) {
        if (!Double.isFinite(value) || value <= 0.0D) {
            return 0.0D;
        }
        return Math.round(value * 100_000_000.0D) / 100_000_000.0D;
    }

    private static double round4(double value) {
        if (!Double.isFinite(value)) {
            return 0.0D;
        }
        return Math.round(value * 10_000.0D) / 10_000.0D;
    }

    private static double round8(double value) {
        if (!Double.isFinite(value)) {
            return 0.0D;
        }
        return Math.round(value * 100_000_000.0D) / 100_000_000.0D;
    }
    private enum Metric {
        ATTEMPTS, TOKENS, COST
    }

    private record MetricCalibration(
            String metric,
            double z,
            double multiplier,
            String method,
            int historicalHours,
            int residualSamples,
            boolean calibrated,
            boolean widened,
            String note
    ) {
        private CapacityHourlyReport.ForecastIntervalCalibration toReport() {
            return new CapacityHourlyReport.ForecastIntervalCalibration(
                    metric, method, TARGET_COVERAGE, Z_95, round4(z), round4(multiplier),
                    historicalHours, residualSamples, calibrated, widened, note);
        }
    }

    private static final class HourAccumulator {
        private final int hourOfDay;
        private int samples;
        private long attempts;
        private long successes;
        private long failures;
        private long rateLimited;
        private long totalLatencyMillis;
        private long maxLatencyMillis;
        private long totalPromptTokens;
        private long totalCompletionTokens;
        private long totalTokens;
        private long usageSamples;
        private double sumAttempts;
        private double sumSquaresAttempts;
        private double sumTokens;
        private double sumSquaresTokens;
        private double sumCost;
        private double sumSquaresCost;
        private HourlyLatencyHistogram histogram = HourlyLatencyHistogram.EMPTY;
        private final List<Double> attemptValues = new ArrayList<>();
        private final List<Double> tokenValues = new ArrayList<>();
        private final List<Double> costValues = new ArrayList<>();

        private HourAccumulator(int hourOfDay) {
            this.hourOfDay = hourOfDay;
        }

        private void add(HourlyTrafficPoint point) {
            long hourAttempts = point == null ? 0L : point.attempts();
            long hourSuccesses = point == null ? 0L : point.successes();
            long hourFailures = point == null ? 0L : point.failures();
            long hourRateLimited = point == null ? 0L : point.rateLimited();
            long hourLatency = point == null ? 0L : point.totalLatencyMillis();
            long hourMaxLatency = point == null ? 0L : point.maxLatencyMillis();
            long hourPrompt = point == null ? 0L : point.promptTokens();
            long hourCompletion = point == null ? 0L : point.completionTokens();
            long hourTokens = point == null ? 0L : point.totalTokens();
            long hourUsageSamples = point == null ? 0L : point.usageSamples();
            double hourCost = point == null ? 0.0D : point.totalCostUsd();
            HourlyLatencyHistogram hourHistogram = point == null
                    ? HourlyLatencyHistogram.EMPTY : point.latencyHistogram();

            samples++;
            attempts += hourAttempts;
            successes += hourSuccesses;
            failures += hourFailures;
            rateLimited += hourRateLimited;
            totalLatencyMillis += hourLatency;
            maxLatencyMillis = Math.max(maxLatencyMillis, hourMaxLatency);
            totalPromptTokens += hourPrompt;
            totalCompletionTokens += hourCompletion;
            totalTokens += hourTokens;
            usageSamples += hourUsageSamples;
            sumAttempts += hourAttempts;
            sumSquaresAttempts += (double) hourAttempts * hourAttempts;
            sumTokens += hourTokens;
            sumSquaresTokens += (double) hourTokens * hourTokens;
            sumCost += hourCost;
            sumSquaresCost += hourCost * hourCost;
            histogram = histogram.plus(hourHistogram);
            attemptValues.add((double) hourAttempts);
            tokenValues.add((double) hourTokens);
            costValues.add(hourCost);
        }

        private List<Double> values(Metric metric) {
            return switch (metric) {
                case ATTEMPTS -> attemptValues;
                case TOKENS -> tokenValues;
                case COST -> costValues;
            };
        }

        private CapacityHourlyReport.TimeOfDayProfile toProfile() {
            double average = samples == 0 ? 0.0D : sumAttempts / samples;
            double variance = samples <= 1 ? 0.0D
                    : Math.max(0.0D, (sumSquaresAttempts - samples * average * average) / (samples - 1));
            double averageTokens = samples == 0 ? 0.0D : sumTokens / samples;
            double tokenVariance = samples <= 1 ? 0.0D
                    : Math.max(0.0D, (sumSquaresTokens - samples * averageTokens * averageTokens) / (samples - 1));
            double averageCost = samples == 0 ? 0.0D : sumCost / samples;
            double costVariance = samples <= 1 ? 0.0D
                    : Math.max(0.0D, (sumSquaresCost - samples * averageCost * averageCost) / (samples - 1));
            return new CapacityHourlyReport.TimeOfDayProfile(
                    hourOfDay,
                    samples,
                    attempts,
                    round4(average),
                    round4(Math.sqrt(variance)),
                    attempts == 0L ? 0.0D : round4((double) successes / attempts),
                    attempts == 0L ? 0.0D : round4((double) rateLimited / attempts),
                    attempts == 0L ? 0.0D : round4((double) totalLatencyMillis / attempts),
                    totalPromptTokens,
                    totalCompletionTokens,
                    totalTokens,
                    usageSamples,
                    round4(averageTokens),
                    round4(Math.sqrt(tokenVariance)),
                    round8(sumCost),
                    round8(averageCost),
                    round8(Math.sqrt(costVariance)),
                    attempts == 0L ? 0.0D : round4((double) usageSamples / attempts),
                    histogram.percentile(50.0D, maxLatencyMillis),
                    histogram.percentile(90.0D, maxLatencyMillis),
                    histogram.percentile(95.0D, maxLatencyMillis),
                    histogram.percentile(99.0D, maxLatencyMillis));
        }

        private static double round4(double value) {
            return Math.round(value * 10_000.0D) / 10_000.0D;
        }

        private static double round8(double value) {
            return Math.round(value * 100_000_000.0D) / 100_000_000.0D;
        }
    }
}
package com.openrouter.relay.capacity;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.quota.ledger.QuotaUsageEntity;
import com.openrouter.relay.quota.ledger.QuotaUsageRepository;
import com.openrouter.relay.traffic.DailyTrafficPoint;
import com.openrouter.relay.traffic.ModelTrafficStatsService;
import com.openrouter.relay.traffic.TrafficBreakdownSummary;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class CapacityForecastService {

    private final ModelTrafficStatsService trafficStatsService;
    private final CapacityAdvisorService capacityAdvisorService;
    private final QuotaUsageRepository quotaUsageRepository;
    private final RelayProperties properties;

    public CapacityForecastService(ModelTrafficStatsService trafficStatsService,
                                   CapacityAdvisorService capacityAdvisorService,
                                   QuotaUsageRepository quotaUsageRepository,
                                   RelayProperties properties) {
        this.trafficStatsService = trafficStatsService;
        this.capacityAdvisorService = capacityAdvisorService;
        this.quotaUsageRepository = quotaUsageRepository;
        this.properties = properties;
    }

    public CapacityForecastReport report(int historyDays, Integer requestedHorizonDays) {
        if (historyDays < 1 || historyDays > 90) {
            throw ApiException.badRequest("days 必须在 1 到 90 之间");
        }
        int defaultHorizon = Math.max(1, properties.getCapacity().getForecastDefaultHorizonDays());
        int maxHorizon = Math.max(defaultHorizon, properties.getCapacity().getForecastMaxHorizonDays());
        int horizonDays = requestedHorizonDays == null ? defaultHorizon : requestedHorizonDays;
        if (horizonDays < 1 || horizonDays > maxHorizon) {
            throw ApiException.badRequest("horizonDays 必须在 1 到 " + maxHorizon + " 之间");
        }
        LocalDate today = LocalDate.now();
        LocalDate start = today.minusDays(historyDays - 1L);

        Map<LocalDate, Long> attemptsByDate = new LinkedHashMap<>();
        for (DailyTrafficPoint point : trafficStatsService.dailyTraffic(historyDays)) {
            attemptsByDate.merge(point.date(), point.attempts(), Long::sum);
        }
        Map<LocalDate, Long> tokensByDate = new LinkedHashMap<>();
        for (QuotaUsageEntity row : quotaUsageRepository.findByDateGreaterThanEqual(start)) {
            tokensByDate.merge(row.getDate(), (long) Math.max(0, row.getUsedTokens()), Long::sum);
        }

        List<Double> attemptSeries = new ArrayList<>(historyDays);
        List<Double> tokenSeries = new ArrayList<>(historyDays);
        long historyAttempts = 0L;
        long historyTokens = 0L;
        for (int i = 0; i < historyDays; i++) {
            LocalDate date = start.plusDays(i);
            long attempts = attemptsByDate.getOrDefault(date, 0L);
            long tokens = tokensByDate.getOrDefault(date, 0L);
            attemptSeries.add((double) attempts);
            tokenSeries.add((double) tokens);
            historyAttempts += attempts;
            historyTokens += tokens;
        }
        double averageAttempts = (double) historyAttempts / historyDays;
        double averageTokens = (double) historyTokens / historyDays;
        Regression attemptRegression = regression(attemptSeries);
        Regression tokenRegression = regression(tokenSeries);

        List<CapacityForecastReport.ForecastDay> forecastDays = new ArrayList<>();
        long projectedAttempts = 0L;
        long projectedTokens = 0L;
        for (int i = 1; i <= horizonDays; i++) {
            double index = historyDays - 1.0D + i;
            long attempts = nonNegativeRound(blend(attemptRegression.predict(index), averageAttempts));
            long tokens = nonNegativeRound(blend(tokenRegression.predict(index), averageTokens));
            projectedAttempts += attempts;
            projectedTokens += tokens;
            forecastDays.add(new CapacityForecastReport.ForecastDay(
                    i, today.plusDays(i), attempts, tokens));
        }
        double projectedDailyAttempts = (double) projectedAttempts / horizonDays;
        double projectedGrowthRate = averageAttempts <= 0.0D
                ? 0.0D : (projectedDailyAttempts - averageAttempts) / averageAttempts;

        CapacityReport capacity = capacityAdvisorService.report(historyDays);
        double volumeRatio = averageAttempts <= 0.0D ? 1.0D : projectedDailyAttempts / averageAttempts;
        double boundedRatio = Math.max(0.5D, Math.min(2.0D, volumeRatio));
        int projectedConcurrency = Math.max(1,
                (int) Math.ceil(capacity.recommendedConcurrency() * boundedRatio));
        int configuredAdviceLimit = Math.max(capacity.currentConcurrency(),
                properties.getCapacity().getMaxRecommendedConcurrency());
        String risk;
        if (projectedConcurrency > configuredAdviceLimit) {
            risk = "exceeds_configured_advice_limit";
        } else if (projectedConcurrency > capacity.currentConcurrency()) {
            risk = "scale_up_recommended";
        } else {
            risk = "sufficient";
        }

        List<CapacityForecastReport.ForecastBreakdown> breakdowns = new ArrayList<>();
        for (TrafficBreakdownSummary summary : trafficStatsService.breakdownSummaries(historyDays)) {
            breakdowns.add(new CapacityForecastReport.ForecastBreakdown(
                    summary.pool(), summary.requestType(), summary.attempts(),
                    round4(summary.successRate()), round4(summary.rateLimitedRate()),
                    round4(summary.averageLatencyMillis()),
                    historyAttempts == 0 ? 0.0D : round4((double) summary.attempts() / historyAttempts)));
        }

        int minSamples = Math.max(1, properties.getTraffic().getMinSamples());
        String confidence;
        if (historyAttempts < minSamples || historyDays < 3) {
            confidence = "low";
        } else if (historyAttempts >= (long) minSamples * 5L) {
            confidence = "high";
        } else {
            confidence = "medium";
        }
        List<String> notes = new ArrayList<>();
        notes.add("based_on_daily_aggregates_no_intraday_peak_prediction");
        if (breakdowns.isEmpty()) {
            notes.add("dimension_breakdown_unavailable");
        }
        if (historyDays < 3) {
            notes.add("short_history_low_confidence");
        }
        return new CapacityForecastReport(
                LocalDateTime.now(), historyDays, horizonDays, confidence,
                historyAttempts, historyTokens, round4(averageAttempts), round4(averageTokens),
                round4(attemptRegression.slope()), round4(tokenRegression.slope()),
                projectedAttempts, projectedTokens, round4(projectedGrowthRate),
                capacity.currentConcurrency(), capacity.recommendedConcurrency(),
                projectedConcurrency, risk, forecastDays, breakdowns, notes);
    }

    private Regression regression(List<Double> values) {
        int n = values.size();
        if (n == 0) {
            return new Regression(0.0D, 0.0D);
        }
        double sumX = 0.0D, sumY = 0.0D, sumXY = 0.0D, sumXX = 0.0D;
        for (int i = 0; i < n; i++) {
            double y = values.get(i);
            sumX += i;
            sumY += y;
            sumXY += i * y;
            sumXX += (double) i * i;
        }
        double denominator = n * sumXX - sumX * sumX;
        double slope = denominator == 0.0D ? 0.0D : (n * sumXY - sumX * sumY) / denominator;
        double intercept = (sumY - slope * sumX) / n;
        return new Regression(slope, intercept);
    }

    private double blend(double regressionPrediction, double average) {
        return regressionPrediction * 0.5D + average * 0.5D;
    }

    private long nonNegativeRound(double value) {
        if (!Double.isFinite(value) || value <= 0.0D) {
            return 0L;
        }
        return (long) Math.ceil(value);
    }

    private double round4(double value) {
        if (!Double.isFinite(value)) {
            return 0.0D;
        }
        return Math.round(value * 10_000.0D) / 10_000.0D;
    }

    private record Regression(double slope, double intercept) {
        private double predict(double index) {
            return slope * index + intercept;
        }
    }
}
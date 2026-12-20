package com.openrouter.relay.calibration;

import com.openrouter.relay.capacity.CapacityAdvisorService;
import com.openrouter.relay.capacity.CapacityReport;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.governance.DataGovernanceService;
import com.openrouter.relay.governance.GovernanceReport;
import com.openrouter.relay.metrics.AlertEvaluator;
import com.openrouter.relay.operations.OperationalEventService;
import com.openrouter.relay.operations.OperationalEventSummary;
import com.openrouter.relay.operations.OperationalMetricsService;
import com.openrouter.relay.operations.OperationalMetricsSummary;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Service
public class ThresholdCalibrationService {

    private final OperationalMetricsService metricsService;
    private final OperationalEventService eventService;
    private final CapacityAdvisorService capacityAdvisorService;
    private final DataGovernanceService governanceService;
    private final AlertEvaluator alertEvaluator;
    private final RelayProperties properties;

    public ThresholdCalibrationService(OperationalMetricsService metricsService,
                                       OperationalEventService eventService,
                                       CapacityAdvisorService capacityAdvisorService,
                                       DataGovernanceService governanceService,
                                       AlertEvaluator alertEvaluator,
                                       RelayProperties properties) {
        this.metricsService = metricsService;
        this.eventService = eventService;
        this.capacityAdvisorService = capacityAdvisorService;
        this.governanceService = governanceService;
        this.alertEvaluator = alertEvaluator;
        this.properties = properties;
    }

    public CalibrationReport report(int requestedDays) {
        if (requestedDays < 1 || requestedDays > 90) {
            throw ApiException.badRequest("days 必须在 1 到 90 之间");
        }
        OperationalMetricsSummary metrics = metricsService.summary(requestedDays);
        OperationalEventSummary events = eventService.summary(requestedDays);
        CapacityReport capacity = capacityAdvisorService.report(requestedDays);
        GovernanceReport governance = governanceService.report();
        int activeAlerts = (int) alertEvaluator.statuses().stream()
                .filter(AlertEvaluator.AlertStatus::active).count();

        List<CalibrationRecommendation> recommendations = new ArrayList<>();
        int minSamples = Math.max(1, properties.getAlert().getMinimumSamples());
        recommendations.add(concurrencyRecommendation(capacity, metrics));
        recommendations.add(contextRecommendation(capacity));
        recommendations.add(trafficWeightRecommendation(capacity));
        recommendations.add(rateRecommendation("relay.alert.queue-rejection-rate",
                properties.getAlert().getQueueRejectionRate(), metrics.queueRejectionRate(),
                metrics.upstreamAttempts() + metrics.queueRejected(), minSamples,
                "queueRejected=" + metrics.queueRejected() + ", attempts=" + metrics.upstreamAttempts()));
        recommendations.add(rateRecommendation("relay.alert.entry-rate-limit-rate",
                properties.getAlert().getEntryRateLimitRate(), metrics.entryRateLimitRate(),
                metrics.entryRequests(), minSamples,
                "entryRateLimited=" + metrics.rateLimited() + ", entryRequests=" + metrics.entryRequests()));
        recommendations.add(rateRecommendation("relay.alert.upstream-429-rate",
                properties.getAlert().getUpstream429Rate(), metrics.upstream429Rate(),
                metrics.upstreamAttempts(), minSamples,
                "cooldowns=" + metrics.cooldowns() + ", attempts=" + metrics.upstreamAttempts()));
        recommendations.add(rateRecommendation("relay.alert.switch-rate",
                properties.getAlert().getSwitchRate(), metrics.switchRate(),
                metrics.chatRequests(), minSamples,
                "switches=" + metrics.switches() + ", chatRequests=" + metrics.chatRequests()));
        recommendations.add(rateRecommendation("relay.alert.upstream-error-rate",
                properties.getAlert().getUpstreamErrorRate(), metrics.upstreamErrorRate(),
                metrics.upstreamAttempts(), minSamples,
                "upstreamFailures=" + metrics.upstreamFailures() + ", attempts=" + metrics.upstreamAttempts()));
        recommendations.add(minimumSamplesRecommendation(metrics, minSamples, requestedDays));
        recommendations.add(retentionRecommendation(governance, requestedDays));

        List<String> warnings = new ArrayList<>();
        if (events.failed() > 0) {
            warnings.add("operational_events_failed=" + events.failed() + "; 先处理失败巡检/自愈/演练事件再应用校准建议");
        }
        if (activeAlerts > 0) {
            warnings.add("active_alerts=" + activeAlerts + "; 告警激活期间禁止放宽阈值");
        }
        long governanceTotalRows = governance.datasets().stream()
                .mapToLong(GovernanceReport.DatasetSnapshot::totalRows).sum();
        long governanceEligibleRows = governance.datasets().stream()
                .mapToLong(GovernanceReport.DatasetSnapshot::eligibleRows).sum();
        if (governanceEligibleRows > 0) {
            warnings.add("governance_eligible_rows=" + governanceEligibleRows + "; 建议先执行治理 dry-run 并评估清理");
        }
        return new CalibrationReport(
                LocalDateTime.now(), requestedDays, minSamples, metrics, events, activeAlerts,
                governance.datasets().size(), governanceTotalRows, governanceEligibleRows,
                warnings, recommendations);
    }

    private CalibrationRecommendation concurrencyRecommendation(CapacityReport capacity,
                                                                OperationalMetricsSummary metrics) {
        boolean change = capacity.recommendedConcurrency() != capacity.currentConcurrency();
        return new CalibrationRecommendation(
                "relay.upstream-concurrency.max-requests",
                String.valueOf(capacity.currentConcurrency()),
                String.valueOf(capacity.recommendedConcurrency()),
                "requests",
                change,
                confidence(capacity.totalAttempts(), properties.getAlert().getMinimumSamples()),
                capacity.concurrencyRecommendationReason(),
                "attempts=" + capacity.totalAttempts() + ", failureRate=" + capacity.failureRate()
                        + ", rateLimitedRate=" + capacity.rateLimitedRate()
                        + ", avgLatencyMillis=" + capacity.averageLatencyMillis(),
                "config_restart",
                "结合入口限流、上游模型 RPM 与数据库连接预算评估后逐级调整"
        );
    }

    private CalibrationRecommendation contextRecommendation(CapacityReport capacity) {
        boolean change = capacity.recommendedRecentMessages() != capacity.currentRecentMessages();
        return new CalibrationRecommendation(
                "relay.context.recent-messages",
                String.valueOf(capacity.currentRecentMessages()),
                String.valueOf(capacity.recommendedRecentMessages()),
                "messages",
                change,
                confidence(capacity.totalQuotaRequests(), properties.getAlert().getMinimumSamples()),
                capacity.contextRecommendationReason(),
                "totalTokens=" + capacity.totalTokens() + ", quotaRequests=" + capacity.totalQuotaRequests()
                        + ", avgTokensPerRequest=" + capacity.averageTokensPerRequest(),
                "config_restart",
                "减少上下文会降低 token 成本，但可能影响长会话质量；增加前确认上下文预算"
        );
    }

    private CalibrationRecommendation trafficWeightRecommendation(CapacityReport capacity) {
        boolean change = Double.compare(capacity.recommendedTrafficRuleWeight(), capacity.currentTrafficRuleWeight()) != 0;
        return new CalibrationRecommendation(
                "scheduling.traffic_performance.weight",
                format(capacity.currentTrafficRuleWeight()),
                format(capacity.recommendedTrafficRuleWeight()),
                "weight",
                change,
                confidence(capacity.totalAttempts(), properties.getTraffic().getMinSamples()),
                capacity.trafficRuleRecommendationReason(),
                "trafficAttempts=" + capacity.totalAttempts() + ", rateLimitedRate=" + capacity.rateLimitedRate()
                        + ", failureRate=" + capacity.failureRate(),
                "scheduling_rule_api",
                "可通过 PUT /v1/admin/scheduling/rules/traffic_performance 灰度生效，无需重启"
        );
    }

    private CalibrationRecommendation rateRecommendation(String parameter, double currentThreshold,
                                                           double observedRate, long samples, int minSamples,
                                                           String evidence) {
        String confidence = confidence(samples, minSamples);
        if (samples < minSamples) {
            return new CalibrationRecommendation(parameter, format(currentThreshold), format(currentThreshold),
                    "ratio", false, "low", "insufficient_metrics_samples", evidence, "config_restart",
                    "样本不足时不调整告警阈值");
        }
        double observed = round4(observedRate);
        if (observed > currentThreshold) {
            return new CalibrationRecommendation(parameter, format(currentThreshold), format(currentThreshold),
                    "ratio", false, confidence, "observed_above_threshold_keep_strict",
                    evidence + ", observedRate=" + observed, "config_restart",
                    "当前处于压力区间，禁止自动放宽阈值；先按 Runbook 排查");
        }
        if (observed <= currentThreshold * 0.5D) {
            double candidate = Math.max(currentThreshold * 0.5D, observed * 2.0D + 0.005D);
            candidate = Math.min(currentThreshold, Math.max(0.01D, round4(candidate)));
            if (candidate < currentThreshold) {
                return new CalibrationRecommendation(parameter, format(currentThreshold), format(candidate),
                        "ratio", true, confidence, "tighten_based_on_low_observed_rate",
                        evidence + ", observedRate=" + observed, "config_restart",
                        "单次最多收紧 50%，调整后观察误报率");
            }
        }
        return new CalibrationRecommendation(parameter, format(currentThreshold), format(currentThreshold),
                "ratio", false, confidence, "stable", evidence + ", observedRate=" + observed,
                "config_restart", "当前阈值与观测范围匹配");
    }

    private CalibrationRecommendation minimumSamplesRecommendation(OperationalMetricsSummary metrics,
                                                                    int current, int days) {
        long dailySamples = Math.max(metrics.entryRequests(), metrics.upstreamAttempts()) / Math.max(1, days);
        int target = current;
        String reason = "stable";
        if (dailySamples >= 1_000L && current < 20) {
            target = 20;
            reason = "high_volume_noise_filter";
        } else if (dailySamples >= 200L && current < 10) {
            target = 10;
            reason = "medium_volume_noise_filter";
        } else if (dailySamples >= 50L && current < 7) {
            target = 7;
            reason = "noise_filter";
        }
        String confidence = dailySamples < 10 ? "low" : dailySamples < 100 ? "medium" : "high";
        return new CalibrationRecommendation(
                "relay.alert.minimum-samples", String.valueOf(current), String.valueOf(target),
                "samples", target != current, confidence, reason,
                "dailySamples=" + dailySamples + ", entryRequests=" + metrics.entryRequests()
                        + ", upstreamAttempts=" + metrics.upstreamAttempts(),
                "config_restart", "提高最小样本可降低低流量误报，但会延迟小样本告警"
        );
    }

    private CalibrationRecommendation retentionRecommendation(GovernanceReport governance, int days) {
        int current = Math.max(0, properties.getGovernance().getTrafficRetentionDays());
        int recommended = current;
        String reason = "stable";
        if (current > 0 && current < days) {
            recommended = days;
            reason = "retention_shorter_than_calibration_window";
        }
        long eligible = governance.datasets().stream()
                .filter(dataset -> "traffic".equals(dataset.dataset()))
                .mapToLong(GovernanceReport.DatasetSnapshot::eligibleRows).findFirst().orElse(0L);
        return new CalibrationRecommendation(
                "relay.governance.traffic-retention-days", String.valueOf(current), String.valueOf(recommended),
                "days", recommended != current, "high", reason,
                "requestedDays=" + days + ", eligibleTrafficRows=" + eligible,
                "config_restart", "保留期必须覆盖容量校准窗口；缩短前先备份并 dry-run"
        );
    }

    private String confidence(long samples, int minSamples) {
        if (samples < minSamples) {
            return "low";
        }
        if (samples >= (long) minSamples * 5L) {
            return "high";
        }
        return "medium";
    }

    private String format(double value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }

    private double round4(double value) {
        return Math.round(value * 10_000.0D) / 10_000.0D;
    }
}
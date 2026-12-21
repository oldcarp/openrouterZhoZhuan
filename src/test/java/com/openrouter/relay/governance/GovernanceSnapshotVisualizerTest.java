package com.openrouter.relay.governance;

import com.openrouter.relay.capacity.CapacityForecastReport;
import com.openrouter.relay.capacity.CapacityHourlyReport;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GovernanceSnapshotVisualizerTest {

    private final GovernanceSnapshotVisualizer visualizer = new GovernanceSnapshotVisualizer();

    @Test
    void rendersSelfContainedVisualReportWithSvgChartsAndEscapedContent() {
        LocalDateTime now = LocalDateTime.parse("2026-12-20T10:15:30");
        LocalDate date = now.toLocalDate();
        GovernanceReport.DatasetSnapshot audit = new GovernanceReport.DatasetSnapshot(
                "audit", "management_audit", 365, 1_000, 50, "cutoff", "old", "new", "active");
        GovernanceReport.DatasetSnapshot traffic = new GovernanceReport.DatasetSnapshot(
                "traffic", "model_traffic_daily", 90, 500, 0, "cutoff", "old", "new", "active");
        GovernanceReport report = new GovernanceReport(now, List.of(audit, traffic),
                Map.of("policy.upsert", 2L), Map.of("rate_limit", 1L), Map.of("success", 1L),
                List.of(new GovernanceReport.TrafficModelSummary("<script>alert(1)</script>",
                        500, 480, 20, 10, 50_000, 100.0D)),
                2, 200, 3, 2, 4, null, null, Map.of());
        GovernanceTrendReport.DailyPoint point = new GovernanceTrendReport.DailyPoint(
                date, 3, 1, 500, 20, 10, 200, 3, 10, 2, 1, 0, 1, 0, 2);
        CapacityForecastReport forecast = new CapacityForecastReport(
                now, 14, 7, "medium", 500, 200, 35.7D, 14.3D, 1.0D, 2.0D,
                100, 80, 0.1D, 4, 5, 5, "scale_up_recommended",
                List.of(new CapacityForecastReport.ForecastDay(1, date.plusDays(1), 20, 15)),
                List.of(), List.of("note"));
        GovernanceTrendReport trend = new GovernanceTrendReport(now, 14, date.minusDays(13), date,
                List.of(point), List.of(point),
                List.of(new GovernanceTrendReport.TrendComparison("traffic_attempts", 500, 450, 0.1111D, "up")),
                List.of(new GovernanceTrendReport.RetentionRecommendation("audit", 365, 273, 1_000, 50,
                        0.05D, "cleanup_now", "eligible_rows_present", "note")),
                forecast);
        CapacityHourlyReport hourly = new CapacityHourlyReport(
                now, 7, 24, "medium", 500, 480, 20, 10, 0, 0, 0.96D, 0.04D, 0.02D, 100.0D,
                24, now.minusHours(1), 80, 10,
                List.of(new CapacityHourlyReport.HourlyPoint(now.minusHours(1), 80, 0.95D, 0.02D, 100.0D)),
                List.of(new CapacityHourlyReport.TimeOfDayProfile(10, 7, 350, 50.0D, 12.0D, 0.96D, 0.02D, 100.0D)),
                List.of(new CapacityHourlyReport.HourlyForecast(1, now.plusHours(1), 11, 7,
                        55, 30, 80, 12.0D, "high")),
                List.of("note"));
        GovernanceSnapshotPayload payload = new GovernanceSnapshotPayload(now, report, trend, hourly);
        GovernanceReportSnapshotEntity snapshot = new GovernanceReportSnapshotEntity();
        snapshot.setId("snap-1");
        snapshot.setGeneratedAt(now);
        snapshot.setTriggerType("MANUAL");
        snapshot.setWindowDays(14);
        snapshot.setHorizonDays(7);
        snapshot.setHourlyDays(7);
        snapshot.setHorizonDays(7);
        snapshot.setTotalRows(1_500);
        snapshot.setEligibleRows(50);
        snapshot.setArchiveStatus("ARCHIVED");
        snapshot.setArchiveTarget("LOCAL");
        snapshot.setArchiveLocation("/tmp/snap-1.json");
        snapshot.setPayloadHash("a".repeat(64));
        snapshot.setPayloadSizeBytes(20_000);

        String html = visualizer.render(snapshot, payload);

        assertThat(html).startsWith("<!doctype html>");
        assertThat(html).contains("OpenRouter Relay 治理报表快照");
        assertThat(html).contains("<svg");
        assertThat(html).contains("每日流量尝试（当前周期）");
        assertThat(html).contains("小时流量尝试（最近48小时）");
        assertThat(html).contains("小时 Tokens");
        assertThat(html).contains("Tokens预测");
        assertThat(html).contains("区间方法");
        assertThat(html).contains("audit");
        assertThat(html).contains("eligible_rows_present");
        assertThat(html).contains("scale_up_recommended");
        assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;");
        assertThat(html).doesNotContain("<script>alert(1)</script>");
    }
}
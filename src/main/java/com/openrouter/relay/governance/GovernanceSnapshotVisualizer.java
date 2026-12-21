package com.openrouter.relay.governance;

import com.openrouter.relay.capacity.CapacityHourlyReport;
import org.springframework.stereotype.Component;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

@Component
public class GovernanceSnapshotVisualizer {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MM-dd", Locale.ROOT);
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("MM-dd HH", Locale.ROOT);

    public String render(GovernanceReportSnapshotEntity snapshot, GovernanceSnapshotPayload payload) {
        GovernanceReport report = payload.governanceReport();
        GovernanceTrendReport trend = payload.trendReport();
        CapacityHourlyReport hourly = payload.hourlyCapacity();
        StringBuilder html = new StringBuilder(24_000);
        html.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"UTF-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>治理报表快照 ").append(esc(snapshot.getId())).append("</title>")
                .append("<style>")
                .append("body{font-family:system-ui,-apple-system,Segoe UI,sans-serif;margin:0;background:#f8fafc;color:#0f172a}")
                .append("main{max-width:1280px;margin:0 auto;padding:24px}")
                .append("h1{font-size:24px;margin:0 0 8px}h2{font-size:19px;margin:28px 0 12px}h3{font-size:15px;margin:0 0 8px}")
                .append(".meta{color:#475569;font-size:13px}.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:12px;margin:16px 0}")
                .append(".card{background:white;border:1px solid #e2e8f0;border-radius:10px;padding:14px;box-shadow:0 1px 2px #0f172a0d}")
                .append(".label{font-size:12px;color:#64748b}.value{font-size:22px;font-weight:700;margin-top:4px}")
                .append(".panel{background:white;border:1px solid #e2e8f0;border-radius:10px;padding:16px;overflow:auto}")
                .append("table{border-collapse:collapse;width:100%;font-size:13px}th,td{padding:8px 10px;border-bottom:1px solid #e2e8f0;text-align:left;white-space:nowrap}")
                .append("th{color:#475569;background:#f1f5f9;font-weight:600}.muted{color:#64748b}.bad{color:#b91c1c}.good{color:#047857}.warn{color:#b45309}")
                .append("svg{width:100%;height:auto;display:block;background:#fff;border-radius:6px}.charts{display:grid;grid-template-columns:1fr;gap:16px}")
                .append("code{background:#f1f5f9;padding:2px 6px;border-radius:4px;font-size:12px}.pill{display:inline-block;padding:2px 8px;border-radius:999px;background:#e2e8f0;font-size:12px}")
                .append("</style></head><body><main>")
                .append("<h1>OpenRouter Relay 治理报表快照</h1>")
                .append("<div class=\"meta\">快照 <code>").append(esc(snapshot.getId())).append("</code> · 生成 ")
                .append(esc(snapshot.getGeneratedAt().toString())).append(" · 触发 ").append(esc(snapshot.getTriggerType()))
                .append(" · 趋势窗口 ").append(snapshot.getWindowDays()).append(" 天 · 小时窗口 ")
                .append(snapshot.getHourlyDays()).append(" 天</div>")
                .append("<div class=\"grid\">")
                .append(card("治理数据集", String.valueOf(report.datasets().size())))
                .append(card("总行数", String.valueOf(snapshot.getTotalRows())))
                .append(card("超期行数", String.valueOf(snapshot.getEligibleRows())))
                .append(card("小时尝试", String.valueOf(hourly.totalAttempts())))
                .append(card("小时 Tokens", String.valueOf(hourly.totalTokens())))
                .append(card("估算成本(USD)", formatCost(hourly.totalCostUsd())))
                .append(card("P95 延迟(ms)", format(hourly.latencyP95Millis())))
                .append(card("峰值小时尝试", String.valueOf(hourly.peakHourlyAttempts())))
                .append(card("日预测尝试", String.valueOf(trend.capacityForecast().projectedAttempts())))
                .append(card("并发风险", trend.capacityForecast().concurrencyRisk()))
                .append("</div>")
                .append("<h2>数据集与保留建议</h2>")
                .append(datasetTable(report, trend))
                .append("<h2>日级趋势</h2><div class=\"panel\">")
                .append(barChart("每日流量尝试（当前周期）",
                        trend.currentPeriod().stream().map(point -> point.date().format(DAY)).toList(),
                        trend.currentPeriod().stream().map(GovernanceTrendReport.DailyPoint::trafficAttempts).toList()))
                .append(comparisonTable(trend))
                .append("</div>")
                .append("<h2>小时级流量</h2><div class=\"panel\">")
                .append(hourlyChart(hourly))
                .append(timeOfDayTable(hourly))
                .append("</div>")
                .append("<h2>小时容量预测</h2><div class=\"panel\">")
                .append(forecastTable(hourly))
                .append("</div>")
                .append("<h2>流量模型 Top 10</h2><div class=\"panel\">")
                .append(modelTable(report))
                .append("</div>")
                .append("<h2>归档信息</h2><div class=\"panel\"><table><tbody>")
                .append(row("归档状态", snapshot.getArchiveStatus()))
                .append(row("归档目标", snapshot.getArchiveTarget()))
                .append(row("归档位置", snapshot.getArchiveLocation()))
                .append(row("归档错误", snapshot.getArchiveError()))
                .append(row("载荷哈希", snapshot.getPayloadHash()))
                .append(row("载荷字节", String.valueOf(snapshot.getPayloadSizeBytes())))
                .append("</tbody></table></div>")
                .append("<p class=\"meta\">本报告为只读快照视图，不包含原始请求明细、Key 或 Secret；所有内容均在服务端生成并经过 HTML 转义。</p>")
                .append("</main></body></html>");
        return html.toString();
    }

    private String datasetTable(GovernanceReport report, GovernanceTrendReport trend) {
        StringBuilder sb = new StringBuilder("<div class=\"panel\"><table><thead><tr>")
                .append("<th>数据集</th><th>总行数</th><th>超期行数</th><th>保留天数</th><th>状态</th>")
                .append("<th>建议动作</th><th>建议原因</th></tr></thead><tbody>");
        java.util.Map<String, GovernanceTrendReport.RetentionRecommendation> recommendations = new java.util.LinkedHashMap<>();
        for (GovernanceTrendReport.RetentionRecommendation item : trend.retentionRecommendations()) {
            recommendations.put(item.dataset(), item);
        }
        for (GovernanceReport.DatasetSnapshot dataset : report.datasets()) {
            GovernanceTrendReport.RetentionRecommendation recommendation = recommendations.get(dataset.dataset());
            sb.append("<tr><td><strong>").append(esc(dataset.dataset())).append("</strong><br><span class=\"muted\">")
                    .append(esc(dataset.tableName())).append("</span></td><td>").append(dataset.totalRows())
                    .append("</td><td>").append(dataset.eligibleRows()).append("</td><td>")
                    .append(dataset.retentionDays() == 0 ? "永久" : dataset.retentionDays()).append("</td><td>")
                    .append(esc(dataset.status())).append("</td><td>")
                    .append(esc(recommendation == null ? "-" : recommendation.action())).append("</td><td>")
                    .append(esc(recommendation == null ? "-" : recommendation.reason()))
                    .append("</td></tr>");
        }
        return sb.append("</tbody></table></div>").toString();
    }

    private String comparisonTable(GovernanceTrendReport trend) {
        StringBuilder sb = new StringBuilder("<h3 style=\"margin-top:16px\">周期环比</h3><table><thead><tr>")
                .append("<th>指标</th><th>当前周期</th><th>上一周期</th><th>变化率</th><th>方向</th></tr></thead><tbody>");
        for (GovernanceTrendReport.TrendComparison item : trend.comparisons()) {
            sb.append("<tr><td>").append(esc(item.metric())).append("</td><td>").append(item.currentTotal())
                    .append("</td><td>").append(item.previousTotal()).append("</td><td>")
                    .append(formatRate(item.changeRate())).append("</td><td>").append(esc(item.direction()))
                    .append("</td></tr>");
        }
        return sb.append("</tbody></table>").toString();
    }

    private String hourlyChart(CapacityHourlyReport hourly) {
        List<CapacityHourlyReport.HourlyPoint> points = hourly.hourlySeries();
        int from = Math.max(0, points.size() - 48);
        List<CapacityHourlyReport.HourlyPoint> tail = points.subList(from, points.size());
        List<String> labels = new ArrayList<>();
        List<Long> values = new ArrayList<>();
        for (CapacityHourlyReport.HourlyPoint point : tail) {
            labels.add(point.hourStart().format(HOUR));
            values.add(point.attempts());
        }
        return barChart("小时流量尝试（最近48小时）", labels, values);
    }

    private String timeOfDayTable(CapacityHourlyReport hourly) {
        List<CapacityHourlyReport.TimeOfDayProfile> top = hourly.timeOfDayProfile().stream()
                .filter(item -> item.totalAttempts() > 0L)
                .sorted(Comparator.comparingDouble(CapacityHourlyReport.TimeOfDayProfile::averageAttempts).reversed()
                        .thenComparingInt(CapacityHourlyReport.TimeOfDayProfile::hourOfDay))
                .limit(8)
                .toList();
        if (top.isEmpty()) {
            return "<p class=\"muted\">暂无已完成小时的时间段画像。</p>";
        }
        StringBuilder sb = new StringBuilder("<h3 style=\"margin-top:16px\">时间段画像峰值</h3><table><thead><tr>")
                .append("<th>小时</th><th>样本</th><th>平均 attempts</th><th>标准差</th><th>成功率</th><th>429率</th><th>平均延迟(ms)</th></tr></thead><tbody>");
        for (CapacityHourlyReport.TimeOfDayProfile item : top) {
            sb.append("<tr><td>").append(String.format(Locale.ROOT, "%02d:00", item.hourOfDay()))
                    .append("</td><td>").append(item.sampleCount())
                    .append("</td><td>").append(format(item.averageAttempts()))
                    .append("</td><td>").append(format(item.standardDeviation()))
                    .append("</td><td>").append(formatRate(item.successRate()))
                    .append("</td><td>").append(formatRate(item.rateLimitRate()))
                    .append("</td><td>").append(format(item.averageLatencyMillis()))
                    .append("</td></tr>");
        }
        return sb.append("</tbody></table>").toString();
    }

    private String forecastTable(CapacityHourlyReport hourly) {
        if (hourly.hourlyForecast().isEmpty()) {
            return "<p class=\"muted\">暂无预测数据。</p>";
        }
        StringBuilder sb = new StringBuilder("<table><thead><tr><th>小时</th><th>样本</th>")
                .append("<th>尝试预测</th><th>尝试区间</th><th>Tokens预测</th><th>Tokens区间</th>")
                .append("<th>成本预测(USD)</th><th>成本区间</th><th>置信度</th><th>区间方法</th></tr></thead><tbody>");
        for (CapacityHourlyReport.HourlyForecast item : hourly.hourlyForecast()) {
            sb.append("<tr><td>").append(esc(item.hourStart().format(HOUR))).append("</td><td>")
                    .append(item.sampleCount()).append("</td><td>").append(item.projectedAttempts())
                    .append("</td><td>").append(item.lowerAttempts()).append(" - ")
                    .append(item.upperAttempts()).append("</td><td>").append(item.projectedTokens())
                    .append("</td><td>").append(item.lowerTokens()).append(" - ").append(item.upperTokens())
                    .append("</td><td>").append(formatCost(item.projectedCostUsd()))
                    .append("</td><td>").append(formatCost(item.lowerCostUsd())).append(" - ")
                    .append(formatCost(item.upperCostUsd())).append("</td><td>")
                    .append(esc(item.confidence())).append("</td><td>").append(esc(item.intervalMethod()))
                    .append("</td></tr>");
        }
        return sb.append("</tbody></table>").toString();
    }

    private String modelTable(GovernanceReport report) {
        if (report.trafficByModel().isEmpty()) {
            return "<p class=\"muted\">暂无模型流量数据。</p>";
        }
        StringBuilder sb = new StringBuilder("<table><thead><tr><th>模型</th><th>Attempts</th><th>成功率</th><th>429</th><th>平均延迟(ms)</th></tr></thead><tbody>");
        int count = 0;
        for (GovernanceReport.TrafficModelSummary model : report.trafficByModel()) {
            if (count++ >= 10) {
                break;
            }
            double successRate = model.attempts() == 0 ? 0.0D : (double) model.successes() / model.attempts();
            sb.append("<tr><td>").append(esc(model.modelId())).append("</td><td>").append(model.attempts())
                    .append("</td><td>").append(formatRate(successRate)).append("</td><td>")
                    .append(model.rateLimited()).append("</td><td>").append(format(model.averageLatencyMillis()))
                    .append("</td></tr>");
        }
        return sb.append("</tbody></table>").toString();
    }

    private String barChart(String title, List<String> labels, List<Long> values) {
        if (values == null || values.isEmpty()) {
            return "<h3>" + esc(title) + "</h3><p class=\"muted\">暂无数据</p>";
        }
        int count = values.size();
        int width = Math.max(720, 70 + count * 24);
        int height = 240;
        int left = 50;
        int right = 20;
        int top = 24;
        int bottom = 190;
        long max = 1L;
        for (Long value : values) {
            if (value != null && value > max) {
                max = value;
            }
        }
        double step = (double) (width - left - right) / count;
        double barWidth = Math.max(4.0D, step - 4.0D);
        StringBuilder svg = new StringBuilder("<h3>").append(esc(title)).append("</h3>")
                .append("<svg viewBox=\"0 0 ").append(width).append(' ').append(height)
                .append("\" role=\"img\" aria-label=\"").append(esc(title)).append("\">")
                .append("<line x1=\"").append(left).append("\" y1=\"").append(bottom).append("\" x2=\"")
                .append(width - right).append("\" y2=\"").append(bottom).append("\" stroke=\"#94a3b8\"/>")
                .append("<text x=\"4\" y=\"28\" font-size=\"11\" fill=\"#64748b\">").append(max).append("</text>")
                .append("<text x=\"20\" y=\"").append(bottom).append("\" font-size=\"11\" fill=\"#64748b\">0</text>");
        int labelStep = Math.max(1, (int) Math.ceil(count / 12.0D));
        for (int index = 0; index < count; index++) {
            long value = values.get(index) == null ? 0L : values.get(index);
            double barHeight = ((double) value / max) * (bottom - top);
            double x = left + index * step + (step - barWidth) / 2.0D;
            double y = bottom - barHeight;
            svg.append("<rect x=\"").append(format2(x)).append("\" y=\"").append(format2(y))
                    .append("\" width=\"").append(format2(barWidth)).append("\" height=\"")
                    .append(format2(barHeight)).append("\" rx=\"2\" fill=\"#2563eb\"><title>")
                    .append(esc(labels.get(index))).append(": ").append(value).append("</title></rect>");
            if (index % labelStep == 0) {
                svg.append("<text x=\"").append(format2(x)).append("\" y=\"225\" font-size=\"10\" fill=\"#64748b\">")
                        .append(esc(labels.get(index))).append("</text>");
            }
        }
        svg.append("</svg>");
        return svg.toString();
    }

    private String card(String label, String value) {
        return "<div class=\"card\"><div class=\"label\">" + esc(label)
                + "</div><div class=\"value\">" + esc(value) + "</div></div>";
    }

    private String row(String label, String value) {
        return "<tr><th>" + esc(label) + "</th><td>" + (value == null || value.isBlank() ? "-" : esc(value)) + "</td></tr>";
    }

    private String format(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private String format2(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private String formatRate(double value) {
        return String.format(Locale.ROOT, "%.2f%%", value * 100.0D);
    }

    private String formatCost(double value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    private String esc(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
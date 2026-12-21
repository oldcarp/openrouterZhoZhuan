package com.openrouter.relay.calibration;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Component
public class CalibrationExperimentVisualizer {

    public String render(CalibrationExperimentReport report) {
        StringBuilder body = new StringBuilder(16_000);
        body.append("<h1>校准实验复盘</h1>")
                .append("<div class=\"meta\">实验 <code>").append(esc(report.id()))
                .append("</code> · 模式 ").append(esc(report.mode()))
                .append(" · 参数 <code>").append(esc(report.parameter()))
                .append("</code> · 启动者 ").append(esc(report.createdBy())).append("</div>");
        appendExperimentBody(body, report, "2");
        body.append("<p class=\"meta\">本报告为只读复盘视图，不包含原始请求、API Key 或 Secret；")
                .append("数据来自实验分组聚合表，动态内容均在服务端经过 HTML 转义。</p>");
        return page("校准实验复盘 " + report.id(), body.toString());
    }

    public String renderComparison(CalibrationExperimentComparison comparison,
                                   CalibrationExperimentReport from,
                                   CalibrationExperimentReport to) {
        StringBuilder body = new StringBuilder(24_000);
        body.append("<h1>校准实验历史对比</h1>")
                .append("<div class=\"meta\">基准 <code>").append(esc(from.id()))
                .append("</code> · 对比 <code>").append(esc(to.id())).append("</code> · ")
                .append(comparison.comparable() ? "同模式同参数，可直接比较" : "模式或参数不同，仅作历史参考")
                .append("</div>");
        body.append("<div class=\"grid\">")
                .append(card("可比性", comparison.comparable() ? "同口径" : "仅参考"))
                .append(card("基准状态", display(from.status()) + " / " + display(from.outcome())))
                .append(card("对比状态", display(to.status()) + " / " + display(to.outcome())))
                .append(card("基准样本", String.valueOf(totalAttempts(from))))
                .append(card("对比样本", String.valueOf(totalAttempts(to))))
                .append("</div>");
        body.append("<h2>决策与结果差异</h2>").append(decisionComparisonTable(comparison, from, to));
        body.append("<h2>分组指标变化（对比实验 - 基准实验）</h2>").append(variantDeltaTable(comparison));
        body.append("<h2>CANARY 处置效果</h2>").append(effectTable(comparison));
        body.append("<h2>基准实验 A</h2>");
        appendExperimentBody(body, from, "3");
        body.append("<h2>对比实验 B</h2>");
        appendExperimentBody(body, to, "3");
        body.append("<p class=\"meta\">对比只展示聚合指标差异，不替代业务质量、成本与人工采纳评估；")
                .append("历史实验不会因对比自动修改任何调度规则。</p>");
        return page("校准实验对比 " + from.id() + " vs " + to.id(), body.toString());
    }

    private void appendExperimentBody(StringBuilder body, CalibrationExperimentReport report, String headingLevel) {
        String h = headingLevel;
        body.append("<div class=\"grid\">")
                .append(card("状态", display(report.status())))
                .append(card("结论", display(report.outcome())))
                .append(card("模式", report.mode()))
                .append(card("灰度比例", report.canaryPercent() + "%"))
                .append(card("目标样本", String.valueOf(report.minSamples())))
                .append(card("目标规则", display(report.targetRule())))
                .append("</div>");
        body.append("<h").append(h).append(">实验信息与时间线</h").append(h).append(">")
                .append(timelineTable(report));
        body.append("<h").append(h).append(">分组指标</h").append(h).append(">")
                .append(metricsTable(report))
                .append("<div class=\"panel\">")
                .append(rateChart(report))
                .append(latencyChart(report))
                .append("</div>");
        body.append("<h").append(h).append(">停止条件与守卫</h").append(h).append(">")
                .append(guardrailTable(report));
    }
    private String timelineTable(CalibrationExperimentReport report) {
        return new StringBuilder("<div class=\"panel\"><table><tbody>")
                .append(row("实验 ID", report.id()))
                .append(row("计划 ID", display(report.planId())))
                .append(row("目标规则", display(report.targetRule())))
                .append(row("基线值", display(report.baselineValue())))
                .append(row("候选值", display(report.candidateValue())))
                .append(row("决策原因", display(report.decisionReason())))
                .append(row("停止条件", "最小样本提前结束=" + yesNo(report.stopWhenMinSamplesReached())
                        + "；激活告警自动回滚=" + yesNo(report.stopOnActiveAlert())))
                .append(row("创建时间", report.createdAt() == null ? "-" : report.createdAt().toString()))
                .append(row("开始时间", report.startedAt() == null ? "-" : report.startedAt().toString()))
                .append(row("计划结束", report.endsAt() == null ? "-" : report.endsAt().toString()))
                .append(row("实际结束", report.endedAt() == null ? "-" : report.endedAt().toString()))
                .append(row("人工采纳", report.promotedAt() == null ? "-" : report.promotedAt().toString()))
                .append(row("备注", display(report.notes())))
                .append("</tbody></table></div>").toString();
    }

    private String metricsTable(CalibrationExperimentReport report) {
        StringBuilder sb = new StringBuilder("<div class=\"panel\"><table><thead><tr>")
                .append("<th>分组</th><th>尝试</th><th>成功</th><th>失败</th><th>429</th>")
                .append("<th>成功率</th><th>失败率</th><th>429率</th><th>平均延迟(ms)</th></tr></thead><tbody>");
        for (CalibrationExperimentMetrics.VariantMetrics variant : variants(report)) {
            sb.append("<tr><td><strong>").append(esc(variant.variant())).append("</strong></td><td>")
                    .append(variant.attempts()).append("</td><td>").append(variant.successes())
                    .append("</td><td>").append(variant.failures()).append("</td><td>")
                    .append(variant.rateLimited()).append("</td><td>")
                    .append(formatRate(variant.successRate())).append("</td><td>")
                    .append(formatRate(variant.failureRate())).append("</td><td>")
                    .append(formatRate(variant.rateLimitRate())).append("</td><td>")
                    .append(format(variant.averageLatencyMillis())).append("</td></tr>");
        }
        return sb.append("</tbody></table></div>").toString();
    }

    private String guardrailTable(CalibrationExperimentReport report) {
        CalibrationExperimentReport.Guardrails guardrails = report.guardrails();
        CalibrationExperimentMetrics.VariantMetrics control = report.metrics().control();
        CalibrationExperimentMetrics.VariantMetrics treatment = report.metrics().treatment();
        CalibrationExperimentMetrics.VariantMetrics observation = report.metrics().observation();
        boolean enoughCanary = control.attempts() >= guardrails.guardrailMinSamples()
                && treatment.attempts() >= guardrails.guardrailMinSamples();
        boolean enoughObservation = observation.attempts() >= guardrails.guardrailMinSamples();
        StringBuilder sb = new StringBuilder("<div class=\"panel\"><table><thead><tr>")
                .append("<th>守卫</th><th>配置</th><th>观测</th><th>样本门槛</th><th>状态</th></tr></thead><tbody>");
        boolean alertBreach = report.stopOnActiveAlert() && report.decisionReason() != null
                && report.decisionReason().contains("active_alert");
        sb.append(guardrailRow("激活告警", report.stopOnActiveAlert() ? "触发即回滚" : "不自动停止",
                "由评估实例告警状态判定", guardrails.guardrailMinSamples(),
                alertBreach ? "BREACHED" : "CONFIGURED", alertBreach));
        if (CalibrationExperimentConstants.MODE_CANARY.equals(report.mode())) {
            boolean failureBreach = enoughCanary
                    && (treatment.failureRate() > control.failureRate() + guardrails.maxFailureRateIncrease()
                    || treatment.failureRate() > guardrails.maxAbsoluteFailureRate());
            boolean rateBreach = enoughCanary
                    && (treatment.rateLimitRate() > control.rateLimitRate()
                    + guardrails.maxRateLimitRateIncrease()
                    || treatment.rateLimitRate() > guardrails.maxAbsoluteRateLimitRate());
            boolean latencyBreach = enoughCanary && control.averageLatencyMillis() > 0.0D
                    && treatment.averageLatencyMillis()
                    > control.averageLatencyMillis() * guardrails.maxLatencyIncreaseRatio();
            sb.append(guardrailRow("TREATMENT 失败率",
                    "差值≤" + formatRate(guardrails.maxFailureRateIncrease())
                            + " 且绝对值≤" + formatRate(guardrails.maxAbsoluteFailureRate()),
                    formatRate(treatment.failureRate()) + "（CONTROL "
                            + formatRate(control.failureRate()) + "）",
                    guardrails.guardrailMinSamples(), status(enoughCanary, failureBreach), failureBreach));
            sb.append(guardrailRow("TREATMENT 429率",
                    "差值≤" + formatRate(guardrails.maxRateLimitRateIncrease())
                            + " 且绝对值≤" + formatRate(guardrails.maxAbsoluteRateLimitRate()),
                    formatRate(treatment.rateLimitRate()) + "（CONTROL "
                            + formatRate(control.rateLimitRate()) + "）",
                    guardrails.guardrailMinSamples(), status(enoughCanary, rateBreach), rateBreach));
            double ratio = control.averageLatencyMillis() <= 0.0D ? 0.0D
                    : treatment.averageLatencyMillis() / control.averageLatencyMillis();
            sb.append(guardrailRow("TREATMENT 延迟",
                    "≤ CONTROL × " + format(guardrails.maxLatencyIncreaseRatio()),
                    format(ratio) + " 倍（CONTROL " + format(control.averageLatencyMillis()) + "ms）",
                    guardrails.guardrailMinSamples(), status(enoughCanary, latencyBreach), latencyBreach));
        } else {
            boolean failureBreach = enoughObservation
                    && observation.failureRate() > guardrails.maxAbsoluteFailureRate();
            boolean rateBreach = enoughObservation
                    && observation.rateLimitRate() > guardrails.maxAbsoluteRateLimitRate();
            sb.append(guardrailRow("OBSERVATION 失败率",
                    "≤" + formatRate(guardrails.maxAbsoluteFailureRate()),
                    formatRate(observation.failureRate()), guardrails.guardrailMinSamples(),
                    status(enoughObservation, failureBreach), failureBreach));
            sb.append(guardrailRow("OBSERVATION 429率",
                    "≤" + formatRate(guardrails.maxAbsoluteRateLimitRate()),
                    formatRate(observation.rateLimitRate()), guardrails.guardrailMinSamples(),
                    status(enoughObservation, rateBreach), rateBreach));
        }
        return sb.append("</tbody></table></div>").toString();
    }

    private String guardrailRow(String name, String configured, String observed, int samples,
                                String status, boolean breach) {
        return "<tr><td>" + esc(name) + "</td><td>" + esc(configured) + "</td><td>" + esc(observed)
                + "</td><td>" + samples + "</td><td class=\"" + (breach ? "bad" : "muted") + "\">"
                + esc(status) + "</td></tr>";
    }
    private String decisionComparisonTable(CalibrationExperimentComparison comparison,
                                           CalibrationExperimentReport from,
                                           CalibrationExperimentReport to) {
        return new StringBuilder("<div class=\"panel\"><table><thead><tr>")
                .append("<th>项目</th><th>基准实验 A</th><th>对比实验 B</th></tr></thead><tbody>")
                .append(row2("实验 ID", from.id(), to.id()))
                .append(row2("模式", from.mode(), to.mode()))
                .append(row2("参数", from.parameter(), to.parameter()))
                .append(row2("状态", display(from.status()), display(to.status())))
                .append(row2("结论", display(from.outcome()), display(to.outcome())))
                .append(row2("决策原因", display(from.decisionReason()), display(to.decisionReason())))
                .append(row2("灰度比例", from.canaryPercent() + "%", to.canaryPercent() + "%"))
                .append(row2("总样本", String.valueOf(totalAttempts(from)), String.valueOf(totalAttempts(to))))
                .append(row2("目标样本", String.valueOf(from.minSamples()), String.valueOf(to.minSamples())))
                .append("</tbody></table></div>").toString();
    }

    private String variantDeltaTable(CalibrationExperimentComparison comparison) {
        StringBuilder sb = new StringBuilder("<div class=\"panel\"><table><thead><tr>")
                .append("<th>分组</th><th>尝试 Δ</th><th>成功 Δ</th><th>失败 Δ</th><th>429 Δ</th>")
                .append("<th>成功率 Δ</th><th>失败率 Δ</th><th>429率 Δ</th><th>平均延迟 Δ(ms)</th>")
                .append("</tr></thead><tbody>");
        sb.append(deltaRow("CONTROL", comparison.controlDelta()));
        sb.append(deltaRow("TREATMENT", comparison.treatmentDelta()));
        sb.append(deltaRow("OBSERVATION", comparison.observationDelta()));
        return sb.append("</tbody></table></div>").toString();
    }

    private String deltaRow(String name, CalibrationExperimentComparison.VariantDelta delta) {
        return "<tr><td><strong>" + esc(name) + "</strong></td><td>" + signed(delta.attemptsDelta())
                + "</td><td>" + signed(delta.successesDelta()) + "</td><td>" + signed(delta.failuresDelta())
                + "</td><td>" + signed(delta.rateLimitedDelta()) + "</td><td>"
                + signedRate(delta.successRateDelta()) + "</td><td>" + signedRate(delta.failureRateDelta())
                + "</td><td>" + signedRate(delta.rateLimitRateDelta()) + "</td><td>"
                + signed(delta.averageLatencyMillisDelta()) + "</td></tr>";
    }

    private String effectTable(CalibrationExperimentComparison comparison) {
        CalibrationExperimentComparison.EffectComparison from = comparison.fromEffect();
        CalibrationExperimentComparison.EffectComparison to = comparison.toEffect();
        return new StringBuilder("<div class=\"panel\"><table><thead><tr>")
                .append("<th>指标</th><th>基准实验 A</th><th>对比实验 B</th></tr></thead><tbody>")
                .append(row2("样本是否足够复核", yesNo(from.eligibleForReview()), yesNo(to.eligibleForReview())))
                .append(row2("TREATMENT - CONTROL 成功率", signedRate(from.treatmentMinusControlSuccessRate()),
                        signedRate(to.treatmentMinusControlSuccessRate())))
                .append(row2("TREATMENT - CONTROL 失败率", signedRate(from.treatmentMinusControlFailureRate()),
                        signedRate(to.treatmentMinusControlFailureRate())))
                .append(row2("TREATMENT - CONTROL 429率", signedRate(from.treatmentMinusControlRateLimitRate()),
                        signedRate(to.treatmentMinusControlRateLimitRate())))
                .append(row2("TREATMENT / CONTROL 延迟",
                        format(from.treatmentToControlLatencyRatio()),
                        format(to.treatmentToControlLatencyRatio())))
                .append("</tbody></table></div>").toString();
    }

    private String rateChart(CalibrationExperimentReport report) {
        List<CalibrationExperimentMetrics.VariantMetrics> variants = variants(report);
        int width = 720;
        int height = 240;
        int left = 50;
        int bottom = 190;
        int top = 24;
        int groupWidth = (width - left - 20) / Math.max(1, variants.size());
        int barWidth = Math.max(12, Math.min(30, (groupWidth - 24) / 3));
        StringBuilder svg = new StringBuilder("<h3>成功率 / 失败率 / 429率</h3>")
                .append("<svg viewBox=\"0 0 ").append(width).append(' ').append(height)
                .append("\" role=\"img\" aria-label=\"实验分组稳定性比率\">")
                .append("<line x1=\"").append(left).append("\" y1=\"").append(bottom).append("\" x2=\"")
                .append(width - 20).append("\" y2=\"").append(bottom).append("\" stroke=\"#94a3b8\"/>")
                .append("<text x=\"4\" y=\"28\" font-size=\"11\" fill=\"#64748b\">100%</text>")
                .append("<text x=\"20\" y=\"").append(bottom).append("\" font-size=\"11\" fill=\"#64748b\">0%</text>");
        String[] colors = {"#059669", "#dc2626", "#d97706"};
        for (int index = 0; index < variants.size(); index++) {
            CalibrationExperimentMetrics.VariantMetrics variant = variants.get(index);
            double groupX = left + index * groupWidth + 12.0D;
            double[] values = {variant.successRate(), variant.failureRate(), variant.rateLimitRate()};
            String[] labels = {"成功", "失败", "429"};
            for (int bar = 0; bar < values.length; bar++) {
                double value = Math.max(0.0D, Math.min(1.0D, values[bar]));
                double barHeight = value * (bottom - top);
                double x = groupX + bar * (barWidth + 4.0D);
                double y = bottom - barHeight;
                svg.append("<rect x=\"").append(format1(x)).append("\" y=\"").append(format1(y))
                        .append("\" width=\"").append(barWidth).append("\" height=\"")
                        .append(format1(barHeight)).append("\" rx=\"2\" fill=\"").append(colors[bar])
                        .append("\"><title>").append(esc(variant.variant())).append(' ')
                        .append(labels[bar]).append(": ").append(formatRate(value))
                        .append("</title></rect>");
            }
            svg.append("<text x=\"").append(format1(groupX + 16.0D)).append("\" y=\"222\" font-size=\"11\" fill=\"#334155\">")
                    .append(esc(variant.variant())).append("</text>");
        }
        svg.append("<g font-size=\"11\" fill=\"#475569\">")
                .append("<rect x=\"500\" y=\"12\" width=\"10\" height=\"10\" fill=\"#059669\"/><text x=\"514\" y=\"21\">成功</text>")
                .append("<rect x=\"556\" y=\"12\" width=\"10\" height=\"10\" fill=\"#dc2626\"/><text x=\"570\" y=\"21\">失败</text>")
                .append("<rect x=\"612\" y=\"12\" width=\"10\" height=\"10\" fill=\"#d97706\"/><text x=\"626\" y=\"21\">429</text>")
                .append("</g></svg>");
        return svg.toString();
    }

    private String latencyChart(CalibrationExperimentReport report) {
        List<String> labels = new ArrayList<>();
        List<Long> values = new ArrayList<>();
        for (CalibrationExperimentMetrics.VariantMetrics variant : variants(report)) {
            labels.add(variant.variant());
            values.add(Math.round(variant.averageLatencyMillis()));
        }
        return barChart("平均延迟（ms）", labels, values);
    }
    private String barChart(String title, List<String> labels, List<Long> values) {
        if (values == null || values.isEmpty()) {
            return "<h3>" + esc(title) + "</h3><p class=\"muted\">暂无数据</p>";
        }
        int count = values.size();
        int width = 720;
        int height = 220;
        int left = 50;
        int right = 20;
        int top = 24;
        int bottom = 170;
        long max = 1L;
        for (Long value : values) {
            if (value != null && value > max) {
                max = value;
            }
        }
        double step = (double) (width - left - right) / count;
        double barWidth = Math.max(8.0D, Math.min(48.0D, step - 12.0D));
        StringBuilder svg = new StringBuilder("<h3>").append(esc(title)).append("</h3>")
                .append("<svg viewBox=\"0 0 ").append(width).append(' ').append(height)
                .append("\" role=\"img\" aria-label=\"").append(esc(title)).append("\">")
                .append("<line x1=\"").append(left).append("\" y1=\"").append(bottom).append("\" x2=\"")
                .append(width - right).append("\" y2=\"").append(bottom).append("\" stroke=\"#94a3b8\"/>")
                .append("<text x=\"4\" y=\"28\" font-size=\"11\" fill=\"#64748b\">").append(max).append("</text>")
                .append("<text x=\"20\" y=\"").append(bottom).append("\" font-size=\"11\" fill=\"#64748b\">0</text>");
        for (int index = 0; index < count; index++) {
            long value = values.get(index) == null ? 0L : values.get(index);
            double barHeight = ((double) value / max) * (bottom - top);
            double x = left + index * step + (step - barWidth) / 2.0D;
            double y = bottom - barHeight;
            svg.append("<rect x=\"").append(format1(x)).append("\" y=\"").append(format1(y))
                    .append("\" width=\"").append(format1(barWidth)).append("\" height=\"")
                    .append(format1(barHeight)).append("\" rx=\"2\" fill=\"#2563eb\"><title>")
                    .append(esc(labels.get(index))).append(": ").append(value).append("</title></rect>")
                    .append("<text x=\"").append(format1(x + barWidth / 2.0D - 20.0D))
                    .append("\" y=\"198\" font-size=\"11\" fill=\"#334155\">")
                    .append(esc(labels.get(index))).append("</text>");
        }
        svg.append("</svg>");
        return svg.toString();
    }

    private String page(String title, String body) {
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + esc(title) + "</title><style>"
                + "body{font-family:system-ui,-apple-system,Segoe UI,sans-serif;margin:0;background:#f8fafc;color:#0f172a}"
                + "main{max-width:1280px;margin:0 auto;padding:24px}"
                + "h1{font-size:24px;margin:0 0 8px}h2{font-size:19px;margin:28px 0 12px}h3{font-size:15px;margin:16px 0 8px}"
                + ".meta{color:#475569;font-size:13px}.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:12px;margin:16px 0}"
                + ".card{background:white;border:1px solid #e2e8f0;border-radius:10px;padding:14px;box-shadow:0 1px 2px #0f172a0d}"
                + ".label{font-size:12px;color:#64748b}.value{font-size:19px;font-weight:700;margin-top:4px;word-break:break-word}"
                + ".panel{background:white;border:1px solid #e2e8f0;border-radius:10px;padding:16px;overflow:auto;margin-bottom:12px}"
                + "table{border-collapse:collapse;width:100%;font-size:13px}th,td{padding:8px 10px;border-bottom:1px solid #e2e8f0;text-align:left;white-space:nowrap}"
                + "th{color:#475569;background:#f1f5f9;font-weight:600}.muted{color:#64748b}.bad{color:#b91c1c;font-weight:600}"
                + ".good{color:#047857}.warn{color:#b45309}code{background:#f1f5f9;padding:2px 6px;border-radius:4px;font-size:12px}"
                + "svg{width:100%;height:auto;display:block;background:#fff;border-radius:6px}"
                + "</style></head><body><main>" + body + "</main></body></html>";
    }

    private String card(String label, String value) {
        return "<div class=\"card\"><div class=\"label\">" + esc(label)
                + "</div><div class=\"value\">" + esc(value) + "</div></div>";
    }

    private String row(String label, String value) {
        return "<tr><th>" + esc(label) + "</th><td>"
                + (value == null || value.isBlank() ? "-" : esc(value)) + "</td></tr>";
    }

    private String row2(String label, String left, String right) {
        return "<tr><td><strong>" + esc(label) + "</strong></td><td>" + esc(display(left))
                + "</td><td>" + esc(display(right)) + "</td></tr>";
    }

    private List<CalibrationExperimentMetrics.VariantMetrics> variants(CalibrationExperimentReport report) {
        return List.of(report.metrics().control(), report.metrics().treatment(), report.metrics().observation());
    }

    private long totalAttempts(CalibrationExperimentReport report) {
        return report.metrics().control().attempts() + report.metrics().treatment().attempts()
                + report.metrics().observation().attempts();
    }

    private String status(boolean enoughSamples, boolean breach) {
        if (!enoughSamples) {
            return "WAITING_SAMPLES";
        }
        return breach ? "BREACHED" : "PASSED";
    }

    private String display(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }

    private String yesNo(boolean value) {
        return value ? "是" : "否";
    }

    private String signed(long value) {
        return value > 0 ? "+" + value : String.valueOf(value);
    }

    private String signed(double value) {
        return String.format(Locale.ROOT, "%+.2f", value);
    }

    private String signedRate(double value) {
        return String.format(Locale.ROOT, "%+.2f%%", value * 100.0D);
    }

    private String format(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private String format1(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private String formatRate(double value) {
        return String.format(Locale.ROOT, "%.2f%%", value * 100.0D);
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
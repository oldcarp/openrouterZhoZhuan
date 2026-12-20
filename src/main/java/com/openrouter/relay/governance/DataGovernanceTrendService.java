package com.openrouter.relay.governance;

import com.openrouter.relay.capacity.CapacityForecastReport;
import com.openrouter.relay.capacity.CapacityForecastService;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DataGovernanceTrendService {

    private final JdbcTemplate jdbcTemplate;
    private final DataGovernanceService governanceService;
    private final CapacityForecastService capacityForecastService;
    private final RelayProperties properties;

    public DataGovernanceTrendService(JdbcTemplate jdbcTemplate,
                                      DataGovernanceService governanceService,
                                      CapacityForecastService capacityForecastService,
                                      RelayProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.governanceService = governanceService;
        this.capacityForecastService = capacityForecastService;
        this.properties = properties;
    }

    public GovernanceTrendReport report(int requestedDays, Integer requestedHorizonDays) {
        if (requestedDays < 1 || requestedDays > 90) {
            throw ApiException.badRequest("days 必须在 1 到 90 之间");
        }
        LocalDate today = LocalDate.now();
        LocalDate currentStart = today.minusDays(requestedDays - 1L);
        LocalDate previousStart = currentStart.minusDays(requestedDays);
        LocalDate endExclusive = today.plusDays(1);
        Map<LocalDate, DayAccumulator> byDate = new LinkedHashMap<>();
        for (LocalDate date = previousStart; !date.isAfter(today); date = date.plusDays(1)) {
            byDate.put(date, new DayAccumulator(date));
        }

        Timestamp fromTimestamp = Timestamp.valueOf(previousStart.atStartOfDay());
        Timestamp endTimestamp = Timestamp.valueOf(endExclusive.atStartOfDay());
        Date fromDate = Date.valueOf(previousStart);
        Date endDate = Date.valueOf(endExclusive);

        countTimestamps("SELECT created_at FROM management_audit WHERE created_at >= ? AND created_at < ?",
                fromTimestamp, endTimestamp, byDate, Counter.AUDIT);
        countTimestamps("SELECT switch_time FROM model_switches WHERE switch_time >= ? AND switch_time < ?",
                fromTimestamp, endTimestamp, byDate, Counter.SWITCH);
        countTimestamps("SELECT archived_at FROM archived_sessions WHERE archived_at >= ? AND archived_at < ?",
                fromTimestamp, endTimestamp, byDate, Counter.ARCHIVED);
        jdbcTemplate.query(
                "SELECT occurred_at, status FROM operational_events WHERE occurred_at >= ? AND occurred_at < ?",
                rs -> {
                    LocalDate date = toLocalDate(rs.getObject(1));
                    DayAccumulator accumulator = byDate.get(date);
                    if (accumulator != null) {
                        accumulator.eventTotal++;
                        if ("failed".equalsIgnoreCase(rs.getString(2))) {
                            accumulator.eventFailed++;
                        }
                    }
                }, fromTimestamp, endTimestamp);
        jdbcTemplate.query(
                "SELECT date, SUM(attempts), SUM(failures), SUM(rate_limited) FROM model_traffic_daily "
                        + "WHERE date >= ? AND date < ? GROUP BY date",
                rs -> {
                    DayAccumulator accumulator = byDate.get(toLocalDate(rs.getObject(1)));
                    if (accumulator != null) {
                        accumulator.trafficAttempts += rs.getLong(2);
                        accumulator.trafficFailures += rs.getLong(3);
                        accumulator.trafficRateLimited += rs.getLong(4);
                    }
                }, fromDate, endDate);
        jdbcTemplate.query(
                "SELECT date, SUM(used_tokens), SUM(request_window_used) FROM api_key_quotas "
                        + "WHERE date >= ? AND date < ? GROUP BY date",
                rs -> {
                    DayAccumulator accumulator = byDate.get(toLocalDate(rs.getObject(1)));
                    if (accumulator != null) {
                        accumulator.trafficTokens += rs.getLong(2);
                        accumulator.quotaRequests += rs.getLong(3);
                    }
                }, fromDate, endDate);
        jdbcTemplate.query(
                "SELECT date, entry_requests, chat_failures, queue_rejected, switches "
                        + "FROM operational_metrics_daily WHERE date >= ? AND date < ?",
                rs -> {
                    DayAccumulator accumulator = byDate.get(toLocalDate(rs.getObject(1)));
                    if (accumulator != null) {
                        accumulator.operationalRequests += rs.getLong(2);
                        accumulator.operationalFailures += rs.getLong(3);
                        accumulator.operationalQueueRejected += rs.getLong(4);
                        accumulator.operationalSwitches += rs.getLong(5);
                    }
                }, fromDate, endDate);

        List<GovernanceTrendReport.DailyPoint> previous = new ArrayList<>();
        List<GovernanceTrendReport.DailyPoint> current = new ArrayList<>();
        for (DayAccumulator accumulator : byDate.values()) {
            if (accumulator.date.isBefore(currentStart)) {
                previous.add(accumulator.toPoint());
            } else {
                current.add(accumulator.toPoint());
            }
        }
        List<GovernanceTrendReport.TrendComparison> comparisons = comparisons(previous, current);
        GovernanceReport governanceReport = governanceService.report();
        List<GovernanceTrendReport.RetentionRecommendation> retention =
                retentionRecommendations(governanceReport);
        CapacityForecastReport forecast = capacityForecastService.report(requestedDays, requestedHorizonDays);
        return new GovernanceTrendReport(
                LocalDateTime.now(), requestedDays, currentStart, today,
                current, previous, comparisons, retention, forecast);
    }

    private void countTimestamps(String sql, Timestamp from, Timestamp to,
                                 Map<LocalDate, DayAccumulator> byDate, Counter counter) {
        jdbcTemplate.query(sql, rs -> {
            DayAccumulator accumulator = byDate.get(toLocalDate(rs.getObject(1)));
            if (accumulator != null) {
                switch (counter) {
                    case AUDIT -> accumulator.auditCount++;
                    case SWITCH -> accumulator.switchCount++;
                    case ARCHIVED -> accumulator.archivedCount++;
                }
            }
        }, from, to);
    }

    private List<GovernanceTrendReport.TrendComparison> comparisons(
            List<GovernanceTrendReport.DailyPoint> previous,
            List<GovernanceTrendReport.DailyPoint> current) {
        List<GovernanceTrendReport.TrendComparison> result = new ArrayList<>();
        result.add(comparison("audit_rows", previous.stream().mapToLong(GovernanceTrendReport.DailyPoint::auditCount).sum(),
                current.stream().mapToLong(GovernanceTrendReport.DailyPoint::auditCount).sum()));
        result.add(comparison("switch_rows", previous.stream().mapToLong(GovernanceTrendReport.DailyPoint::switchCount).sum(),
                current.stream().mapToLong(GovernanceTrendReport.DailyPoint::switchCount).sum()));
        result.add(comparison("traffic_attempts", previous.stream().mapToLong(GovernanceTrendReport.DailyPoint::trafficAttempts).sum(),
                current.stream().mapToLong(GovernanceTrendReport.DailyPoint::trafficAttempts).sum()));
        result.add(comparison("traffic_tokens", previous.stream().mapToLong(GovernanceTrendReport.DailyPoint::trafficTokens).sum(),
                current.stream().mapToLong(GovernanceTrendReport.DailyPoint::trafficTokens).sum()));
        result.add(comparison("operational_requests", previous.stream().mapToLong(GovernanceTrendReport.DailyPoint::operationalRequests).sum(),
                current.stream().mapToLong(GovernanceTrendReport.DailyPoint::operationalRequests).sum()));
        result.add(comparison("operational_failures", previous.stream().mapToLong(GovernanceTrendReport.DailyPoint::operationalFailures).sum(),
                current.stream().mapToLong(GovernanceTrendReport.DailyPoint::operationalFailures).sum()));
        result.add(comparison("operations_events", previous.stream().mapToLong(GovernanceTrendReport.DailyPoint::eventTotal).sum(),
                current.stream().mapToLong(GovernanceTrendReport.DailyPoint::eventTotal).sum()));
        result.add(comparison("archived_sessions", previous.stream().mapToLong(GovernanceTrendReport.DailyPoint::archivedCount).sum(),
                current.stream().mapToLong(GovernanceTrendReport.DailyPoint::archivedCount).sum()));
        return result;
    }

    private GovernanceTrendReport.TrendComparison comparison(String metric, long previous, long current) {
        double changeRate = previous == 0L ? (current == 0L ? 0.0D : 1.0D)
                : (double) (current - previous) / previous;
        String direction = current > previous ? "up" : current < previous ? "down" : "flat";
        return new GovernanceTrendReport.TrendComparison(metric, current, previous, round4(changeRate), direction);
    }

    private List<GovernanceTrendReport.RetentionRecommendation> retentionRecommendations(
            GovernanceReport report) {
        List<GovernanceTrendReport.RetentionRecommendation> recommendations = new ArrayList<>();
        for (GovernanceReport.DatasetSnapshot dataset : report.datasets()) {
            int current = dataset.retentionDays();
            int recommended = current;
            String action;
            String reason;
            double share = dataset.totalRows() == 0 ? 0.0D
                    : (double) dataset.eligibleRows() / dataset.totalRows();
            if (current <= 0) {
                action = "keep";
                reason = "permanent_retention";
            } else if (dataset.totalRows() == 0 || dataset.eligibleRows() == 0) {
                action = "keep";
                reason = "no_expired_rows";
            } else if (dataset.totalRows() >= 1_000L && share >= 0.25D) {
                recommended = Math.max(30, (int) Math.floor(current * 0.75D));
                action = recommended < current ? "reduce" : "cleanup_now";
                reason = recommended < current ? "high_expired_share" : "minimum_retention_floor";
            } else {
                action = "cleanup_now";
                reason = "eligible_rows_present";
            }
            recommendations.add(new GovernanceTrendReport.RetentionRecommendation(
                    dataset.dataset(), current, recommended, dataset.totalRows(), dataset.eligibleRows(),
                    round4(share), action, reason,
                    "变更前备份并先执行 cleanup dry-run；保留期不得短于所需审计/校准窗口"));
        }
        return recommendations;
    }

    private LocalDate toLocalDate(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Date date) {
            return date.toLocalDate();
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toLocalDateTime().toLocalDate();
        }
        if (value instanceof LocalDate date) {
            return date;
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.toLocalDate();
        }
        if (value instanceof Number number) {
            long epoch = number.longValue();
            if (Math.abs(epoch) < 100_000_000_000L) {
                epoch *= 1_000L;
            }
            return Instant.ofEpochMilli(epoch).atZone(ZoneId.systemDefault()).toLocalDate();
        }
        String text = value.toString();
        if (text.length() >= 10) {
            try {
                return LocalDate.parse(text.substring(0, 10));
            } catch (RuntimeException ignored) {
                // Fall through to error below.
            }
        }
        throw new IllegalArgumentException("Unsupported date value: " + value);
    }

    private double round4(double value) {
        if (!Double.isFinite(value)) {
            return 0.0D;
        }
        return Math.round(value * 10_000.0D) / 10_000.0D;
    }

    private enum Counter {
        AUDIT,
        SWITCH,
        ARCHIVED
    }

    private static final class DayAccumulator {
        private final LocalDate date;
        private long auditCount;
        private long switchCount;
        private long trafficAttempts;
        private long trafficFailures;
        private long trafficRateLimited;
        private long trafficTokens;
        private long quotaRequests;
        private long operationalRequests;
        private long operationalFailures;
        private long operationalQueueRejected;
        private long operationalSwitches;
        private long eventTotal;
        private long eventFailed;
        private long archivedCount;

        private DayAccumulator(LocalDate date) {
            this.date = date;
        }

        private GovernanceTrendReport.DailyPoint toPoint() {
            return new GovernanceTrendReport.DailyPoint(
                    date, auditCount, switchCount, trafficAttempts, trafficFailures, trafficRateLimited,
                    trafficTokens, quotaRequests, operationalRequests, operationalFailures,
                    operationalQueueRejected, operationalSwitches, eventTotal, eventFailed, archivedCount);
        }
    }
}
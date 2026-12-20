package com.openrouter.relay.governance;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.coordination.DistributedJobGuard;
import com.openrouter.relay.coordination.LeaseLockManager;
import com.openrouter.relay.exception.ApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
public class DataGovernanceService {

    private static final String CLEANUP_JOB = "data-governance-cleanup";

    private final JdbcTemplate jdbcTemplate;
    private final RelayProperties properties;
    private final DistributedJobGuard jobGuard;

    @Autowired
    public DataGovernanceService(JdbcTemplate jdbcTemplate,
                                 RelayProperties properties,
                                 DistributedJobGuard jobGuard) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.jobGuard = jobGuard;
    }

    public DataGovernanceService(JdbcTemplate jdbcTemplate, RelayProperties properties) {
        this(jdbcTemplate, properties, null);
    }

    public GovernanceCleanupResult cleanup(boolean dryRun) {
        if (dryRun || jobGuard == null) {
            return executeCleanup(dryRun);
        }
        Optional<LeaseLockManager.Lease> lease = jobGuard.tryAcquire(CLEANUP_JOB);
        if (lease.isEmpty()) {
            throw ApiException.conflict("数据治理清理任务正在执行");
        }
        try (LeaseLockManager.Lease ignored = lease.get()) {
            return executeCleanup(false);
        }
    }

    public GovernanceCleanupResult scheduledCleanup() {
        RelayProperties.Governance governance = properties.getGovernance();
        if (!governance.isEnabled()) {
            return null;
        }
        if (jobGuard == null) {
            return executeCleanup(false);
        }
        Optional<LeaseLockManager.Lease> lease = jobGuard.tryAcquire(CLEANUP_JOB);
        if (lease.isEmpty()) {
            log.debug("其他实例正在执行数据治理清理，本实例跳过");
            return null;
        }
        try (LeaseLockManager.Lease ignored = lease.get()) {
            return executeCleanup(false);
        }
    }

    public GovernanceReport report() {
        LocalDateTime now = LocalDateTime.now();
        List<GovernanceReport.DatasetSnapshot> datasets = new ArrayList<>();
        for (GovernanceDataset dataset : GovernanceDataset.values()) {
            datasets.add(snapshot(dataset, now));
        }
        Map<String, Long> auditByAction = groupedCount(
                "SELECT action, COUNT(*) FROM management_audit GROUP BY action ORDER BY COUNT(*) DESC");
        Map<String, Long> switchReasons = groupedCount(
                "SELECT reason, COUNT(*) FROM model_switches GROUP BY reason ORDER BY COUNT(*) DESC");
        Map<String, Long> switchStatuses = groupedCount(
                "SELECT status, COUNT(*) FROM model_switches GROUP BY status ORDER BY COUNT(*) DESC");
        Map<String, Long> archivedByModel = groupedCount(
                "SELECT current_model, COUNT(*) FROM archived_sessions GROUP BY current_model ORDER BY COUNT(*) DESC");

        List<GovernanceReport.TrafficModelSummary> traffic = jdbcTemplate.query(
                "SELECT model_id, SUM(attempts), SUM(successes), SUM(failures), SUM(rate_limited), "
                        + "SUM(total_latency_millis) FROM model_traffic_daily "
                        + "GROUP BY model_id ORDER BY SUM(attempts) DESC",
                (rs, rowNum) -> {
                    long attempts = rs.getLong(2);
                    long latency = rs.getLong(6);
                    return new GovernanceReport.TrafficModelSummary(
                            rs.getString(1), attempts, rs.getLong(3), rs.getLong(4), rs.getLong(5), latency,
                            attempts == 0 ? 0.0D : round4((double) latency / attempts));
                });

        long[] quota = jdbcTemplate.query(
                "SELECT COUNT(*), COALESCE(SUM(used_tokens), 0), COALESCE(SUM(request_window_used), 0) "
                        + "FROM api_key_quotas",
                rs -> {
                    if (!rs.next()) {
                        return new long[]{0, 0, 0};
                    }
                    return new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)};
                });
        ArchiveAggregate archive = jdbcTemplate.query(
                "SELECT COUNT(*), COALESCE(SUM(message_count), 0), MIN(archived_at), MAX(archived_at) "
                        + "FROM archived_sessions",
                rs -> {
                    if (!rs.next()) {
                        return new ArchiveAggregate(0, 0, null, null);
                    }
                    return new ArchiveAggregate(rs.getLong(1), rs.getLong(2),
                            formatValue(rs.getObject(3)), formatValue(rs.getObject(4)));
                });

        return new GovernanceReport(
                now, datasets, auditByAction, switchReasons, switchStatuses, traffic,
                quota[0], quota[1], quota[2],
                archive.sessions(), archive.messages(), archive.oldest(), archive.newest(), archivedByModel
        );
    }

    private GovernanceCleanupResult executeCleanup(boolean dryRun) {
        LocalDateTime startedAt = LocalDateTime.now();
        List<GovernanceCleanupResult.DatasetCleanup> results = new ArrayList<>();
        RelayProperties.Governance governance = properties.getGovernance();
        int batchSize = Math.max(1, governance.getBatchSize());
        int maxBatches = Math.max(1, governance.getMaxBatches());
        for (GovernanceDataset dataset : GovernanceDataset.values()) {
            int retentionDays = dataset.retentionDays(governance);
            if (retentionDays <= 0) {
                results.add(new GovernanceCleanupResult.DatasetCleanup(
                        dataset.dataset(), dataset.tableName(), retentionDays, null,
                        0, 0, 0, false, "disabled"));
                continue;
            }
            Object cutoffParameter = cutoffParameter(dataset, startedAt, retentionDays);
            String cutoffText = cutoffText(dataset, startedAt, retentionDays);
            long eligibleRows = countEligible(dataset, cutoffParameter);
            if (dryRun) {
                results.add(new GovernanceCleanupResult.DatasetCleanup(
                        dataset.dataset(), dataset.tableName(), retentionDays, cutoffText,
                        eligibleRows, 0, 0, false, "dry_run"));
                continue;
            }
            long deleted = 0;
            int batches = 0;
            boolean truncated = false;
            while (batches < maxBatches) {
                int changed = deleteBatch(dataset, cutoffParameter, batchSize);
                batches++;
                deleted += Math.max(0, changed);
                if (changed < batchSize) {
                    break;
                }
                if (batches >= maxBatches) {
                    truncated = countEligible(dataset, cutoffParameter) > 0L;
                }
            }
            String status = truncated ? "truncated" : "completed";
            if (deleted > 0) {
                log.info("数据治理清理完成: dataset={}, retentionDays={}, deleted={}, batches={}, truncated={}",
                        dataset.dataset(), retentionDays, deleted, batches, truncated);
            }
            results.add(new GovernanceCleanupResult.DatasetCleanup(
                    dataset.dataset(), dataset.tableName(), retentionDays, cutoffText,
                    eligibleRows, deleted, batches, truncated, status));
        }
        return new GovernanceCleanupResult(startedAt, LocalDateTime.now(), dryRun, results);
    }

    private GovernanceReport.DatasetSnapshot snapshot(GovernanceDataset dataset, LocalDateTime now) {
        RelayProperties.Governance governance = properties.getGovernance();
        int retentionDays = dataset.retentionDays(governance);
        long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + dataset.tableName(), Long.class);
        long eligible = retentionDays <= 0 ? 0L
                : countEligible(dataset, cutoffParameter(dataset, now, retentionDays));
        MinMax minMax = jdbcTemplate.query(
                "SELECT MIN(" + dataset.timeColumn() + "), MAX(" + dataset.timeColumn() + ") FROM "
                        + dataset.tableName(),
                rs -> {
                    if (!rs.next()) {
                        return new MinMax(null, null);
                    }
                    return new MinMax(formatValue(rs.getObject(1)), formatValue(rs.getObject(2)));
                });
        return new GovernanceReport.DatasetSnapshot(
                dataset.dataset(), dataset.tableName(), retentionDays, total, eligible,
                retentionDays <= 0 ? null : cutoffText(dataset, now, retentionDays),
                minMax.oldest(), minMax.newest(), retentionDays <= 0 ? "disabled" : "active");
    }

    private long countEligible(GovernanceDataset dataset, Object cutoffParameter) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + dataset.tableName() + " WHERE " + dataset.timeColumn() + " < ?",
                Long.class, cutoffParameter);
        return count == null ? 0L : count;
    }

    private int deleteBatch(GovernanceDataset dataset, Object cutoffParameter, int batchSize) {
        String sql = "DELETE FROM " + dataset.tableName() + " WHERE id IN (SELECT id FROM "
                + dataset.tableName() + " WHERE " + dataset.timeColumn() + " < ? LIMIT ?)";
        return jdbcTemplate.update(sql, cutoffParameter, batchSize);
    }

    private Object cutoffParameter(GovernanceDataset dataset, LocalDateTime now, int retentionDays) {
        if (dataset.dateOnly()) {
            return Date.valueOf(now.toLocalDate().minusDays(retentionDays));
        }
        return Timestamp.valueOf(now.minusDays(retentionDays));
    }

    private String cutoffText(GovernanceDataset dataset, LocalDateTime now, int retentionDays) {
        return dataset.dateOnly()
                ? now.toLocalDate().minusDays(retentionDays).toString()
                : now.minusDays(retentionDays).toString();
    }

    private Map<String, Long> groupedCount(String sql) {
        return jdbcTemplate.query(sql, rs -> {
            Map<String, Long> result = new LinkedHashMap<>();
            while (rs.next()) {
                String key = rs.getString(1);
                result.put(key == null ? "unknown" : key, rs.getLong(2));
            }
            return result;
        });
    }

    private String formatValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toLocalDateTime().toString();
        }
        if (value instanceof Date date) {
            return date.toLocalDate().toString();
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.toString();
        }
        if (value instanceof LocalDate date) {
            return date.toString();
        }
        return value.toString();
    }

    private double round4(double value) {
        return Math.round(value * 10_000.0D) / 10_000.0D;
    }

    private record MinMax(String oldest, String newest) {
    }

    private record ArchiveAggregate(long sessions, long messages, String oldest, String newest) {
    }
}
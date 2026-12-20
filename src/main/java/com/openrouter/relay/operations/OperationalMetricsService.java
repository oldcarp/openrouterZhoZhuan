package com.openrouter.relay.operations;

import com.openrouter.relay.config.RelayProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
public class OperationalMetricsService implements OperationalMetricsRecorder {

    private final OperationalMetricsDailyRepository repository;
    private final JdbcTemplate jdbcTemplate;
    private final RelayProperties properties;

    @Autowired
    public OperationalMetricsService(OperationalMetricsDailyRepository repository,
                                     JdbcTemplate jdbcTemplate,
                                     RelayProperties properties) {
        this.repository = repository;
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
    }

    public OperationalMetricsService(OperationalMetricsDailyRepository repository,
                                     RelayProperties properties) {
        this(repository, null, properties);
    }

    @Override
    public void incrementEntryRequests() {
        increment(Metric.ENTRY_REQUESTS);
    }

    @Override
    public void incrementRateLimited() {
        increment(Metric.RATE_LIMITED);
    }

    @Override
    public void incrementQueueRejected() {
        increment(Metric.QUEUE_REJECTED);
    }

    @Override
    public void recordChat(boolean success) {
        increment(Metric.CHAT_REQUESTS);
        if (!success) {
            increment(Metric.CHAT_FAILURES);
        }
    }

    @Override
    public void recordUpstreamAttempt(boolean success) {
        increment(Metric.UPSTREAM_ATTEMPTS);
        if (!success) {
            increment(Metric.UPSTREAM_FAILURES);
        }
    }

    @Override
    public void incrementSwitch() {
        increment(Metric.SWITCHES);
    }

    @Override
    public void incrementRateLimitCooldown() {
        increment(Metric.COOLDOWNS);
    }

    @Override
    public void incrementUpstreamBackoff() {
        increment(Metric.BACKOFFS);
    }

    public OperationalMetricsSummary summary(int requestedDays) {
        int days = requestedDays <= 0 ? properties.getTraffic().getWindowDays() : requestedDays;
        days = Math.max(1, Math.min(90, days));
        LocalDate from = LocalDate.now().minusDays(days - 1L);
        List<OperationalMetricsDailyEntity> rows = repository.findByDateGreaterThanEqual(from);
        long entryRequests = 0L, rateLimited = 0L, queueRejected = 0L;
        long chatRequests = 0L, chatFailures = 0L, upstreamAttempts = 0L, upstreamFailures = 0L;
        long switches = 0L, cooldowns = 0L, backoffs = 0L;
        for (OperationalMetricsDailyEntity row : rows) {
            entryRequests += row.getEntryRequests();
            rateLimited += row.getRateLimited();
            queueRejected += row.getQueueRejected();
            chatRequests += row.getChatRequests();
            chatFailures += row.getChatFailures();
            upstreamAttempts += row.getUpstreamAttempts();
            upstreamFailures += row.getUpstreamFailures();
            switches += row.getSwitches();
            cooldowns += row.getCooldowns();
            backoffs += row.getBackoffs();
        }
        return new OperationalMetricsSummary(days, entryRequests, rateLimited, queueRejected,
                chatRequests, chatFailures, upstreamAttempts, upstreamFailures,
                switches, cooldowns, backoffs);
    }

    private void increment(Metric metric) {
        try {
            LocalDate today = LocalDate.now();
            if (jdbcTemplate != null) {
                incrementAtomically(metric, today);
            } else {
                incrementRepository(metric, today);
            }
        } catch (RuntimeException exception) {
            log.debug("failed to record operational metric {}", metric.column, exception);
        }
    }

    private void incrementAtomically(Metric metric, LocalDate date) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        int updated = jdbcTemplate.update(
                "UPDATE operational_metrics_daily SET " + metric.column + " = " + metric.column
                        + " + 1, last_updated_at = ? WHERE date = ?",
                now, Date.valueOf(date));
        if (updated == 0) {
            try {
                jdbcTemplate.update(
                        "INSERT INTO operational_metrics_daily(id, date, entry_requests, rate_limited, "
                                + "queue_rejected, chat_requests, chat_failures, upstream_attempts, "
                                + "upstream_failures, switches, cooldowns, backoffs, last_updated_at) "
                                + "VALUES (?, ?, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, ?)",
                        date.toString(), Date.valueOf(date), now);
            } catch (DataAccessException race) {
                // Another instance inserted today's row.
            }
            updated = jdbcTemplate.update(
                    "UPDATE operational_metrics_daily SET " + metric.column + " = " + metric.column
                            + " + 1, last_updated_at = ? WHERE date = ?",
                    now, Date.valueOf(date));
        }
        if (updated == 0) {
            throw new IllegalStateException("operational metrics row update failed");
        }
    }

    private void incrementRepository(Metric metric, LocalDate date) {
        OperationalMetricsDailyEntity entity = repository.findByDate(date).orElseGet(() -> {
            OperationalMetricsDailyEntity created = new OperationalMetricsDailyEntity();
            created.setId(date.toString());
            created.setDate(date);
            return created;
        });
        switch (metric) {
            case ENTRY_REQUESTS -> entity.setEntryRequests(entity.getEntryRequests() + 1);
            case RATE_LIMITED -> entity.setRateLimited(entity.getRateLimited() + 1);
            case QUEUE_REJECTED -> entity.setQueueRejected(entity.getQueueRejected() + 1);
            case CHAT_REQUESTS -> entity.setChatRequests(entity.getChatRequests() + 1);
            case CHAT_FAILURES -> entity.setChatFailures(entity.getChatFailures() + 1);
            case UPSTREAM_ATTEMPTS -> entity.setUpstreamAttempts(entity.getUpstreamAttempts() + 1);
            case UPSTREAM_FAILURES -> entity.setUpstreamFailures(entity.getUpstreamFailures() + 1);
            case SWITCHES -> entity.setSwitches(entity.getSwitches() + 1);
            case COOLDOWNS -> entity.setCooldowns(entity.getCooldowns() + 1);
            case BACKOFFS -> entity.setBackoffs(entity.getBackoffs() + 1);
        }
        entity.setLastUpdatedAt(LocalDateTime.now());
        repository.save(entity);
    }

    private enum Metric {
        ENTRY_REQUESTS("entry_requests"),
        RATE_LIMITED("rate_limited"),
        QUEUE_REJECTED("queue_rejected"),
        CHAT_REQUESTS("chat_requests"),
        CHAT_FAILURES("chat_failures"),
        UPSTREAM_ATTEMPTS("upstream_attempts"),
        UPSTREAM_FAILURES("upstream_failures"),
        SWITCHES("switches"),
        COOLDOWNS("cooldowns"),
        BACKOFFS("backoffs");

        private final String column;

        Metric(String column) {
            this.column = column;
        }
    }
}
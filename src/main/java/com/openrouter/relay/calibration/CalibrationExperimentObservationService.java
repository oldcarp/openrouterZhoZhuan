package com.openrouter.relay.calibration;

import com.openrouter.relay.metrics.RelayMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

@Slf4j
@Service
public class CalibrationExperimentObservationService implements CalibrationExperimentRecorder {

    private final JdbcTemplate jdbcTemplate;
    private final CalibrationExperimentMetricRepository repository;
    private final RelayMetrics metrics;

    @Autowired
    public CalibrationExperimentObservationService(JdbcTemplate jdbcTemplate,
                                                   CalibrationExperimentMetricRepository repository,
                                                   RelayMetrics metrics) {
        this.jdbcTemplate = jdbcTemplate;
        this.repository = repository;
        this.metrics = metrics;
    }

    public CalibrationExperimentObservationService(JdbcTemplate jdbcTemplate,
                                                   CalibrationExperimentMetricRepository repository) {
        this(jdbcTemplate, repository, null);
    }

    public CalibrationExperimentObservationService(CalibrationExperimentMetricRepository repository) {
        this(null, repository, null);
    }

    @Override
    public void recordAttempt(String experimentId, String variant, boolean success, long latencyMillis,
                              String errorCode, Integer upstreamStatus) {
        if (experimentId == null || experimentId.isBlank() || variant == null || variant.isBlank()) {
            return;
        }
        String normalizedVariant = normalizeVariant(variant);
        long safeLatency = Math.max(0L, latencyMillis);
        boolean rateLimited = (upstreamStatus != null && upstreamStatus == 429)
                || "rate_limited".equalsIgnoreCase(errorCode);
        recordPrometheus(experimentId, normalizedVariant, success, safeLatency, rateLimited);
        LocalDate today = LocalDate.now();
        try {
            if (jdbcTemplate != null) {
                recordAtomically(experimentId, normalizedVariant, today, success, safeLatency, rateLimited);
            } else {
                recordWithRepository(experimentId, normalizedVariant, today, success, safeLatency, rateLimited);
            }
        } catch (RuntimeException exception) {
            log.debug("failed to record calibration experiment metric, experiment={}, variant={}",
                    experimentId, normalizedVariant, exception);
        }
    }

    public CalibrationExperimentMetrics metrics(String experimentId) {
        long[] control = new long[5];
        long[] treatment = new long[5];
        long[] observation = new long[5];
        if (experimentId == null || experimentId.isBlank()) {
            return new CalibrationExperimentMetrics(null, null, null);
        }
        if (jdbcTemplate != null) {
            jdbcTemplate.query(
                    "SELECT variant, SUM(attempts), SUM(successes), SUM(failures), SUM(rate_limited), "
                            + "SUM(total_latency_millis) FROM calibration_experiment_metrics_daily "
                            + "WHERE experiment_id = ? GROUP BY variant",
                    rs -> {
                        accumulate(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                                rs.getLong(5), rs.getLong(6), control, treatment, observation);
                    }, experimentId);
        } else if (repository != null) {
            List<CalibrationExperimentMetricEntity> rows = repository.findByExperimentId(experimentId);
            for (CalibrationExperimentMetricEntity row : rows) {
                accumulate(row.getVariant(), row.getAttempts(), row.getSuccesses(), row.getFailures(),
                        row.getRateLimited(), row.getTotalLatencyMillis(), control, treatment, observation);
            }
        }
        return new CalibrationExperimentMetrics(
                toMetrics(CalibrationExperimentConstants.VARIANT_CONTROL, control),
                toMetrics(CalibrationExperimentConstants.VARIANT_TREATMENT, treatment),
                toMetrics(CalibrationExperimentConstants.VARIANT_OBSERVATION, observation));
    }

    private void recordPrometheus(String experimentId, String variant, boolean success,
                                  long latencyMillis, boolean rateLimited) {
        if (metrics == null) {
            return;
        }
        try {
            metrics.recordCalibrationExperimentAttempt(experimentId, variant,
                    success, latencyMillis, rateLimited);
        } catch (RuntimeException exception) {
            log.debug("failed to record calibration experiment Prometheus metric, experiment={}",
                    experimentId, exception);
        }
    }

    private void recordAtomically(String experimentId, String variant, LocalDate date,
                                  boolean success, long latencyMillis, boolean rateLimited) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        int updated = increment(experimentId, variant, date, success, latencyMillis, rateLimited, now);
        if (updated == 0) {
            try {
                jdbcTemplate.update(
                        "INSERT INTO calibration_experiment_metrics_daily(id, experiment_id, variant, date, "
                                + "attempts, successes, failures, rate_limited, total_latency_millis, last_updated_at) "
                                + "VALUES (?, ?, ?, ?, 0, 0, 0, 0, 0, ?)",
                        deterministicId(experimentId, variant, date), experimentId, variant,
                        Date.valueOf(date), now);
            } catch (DataAccessException race) {
                // Another instance inserted the same experiment/variant/day row.
            }
            updated = increment(experimentId, variant, date, success, latencyMillis, rateLimited, now);
        }
        if (updated == 0) {
            throw new IllegalStateException("calibration experiment metric row update failed");
        }
    }

    private int increment(String experimentId, String variant, LocalDate date, boolean success,
                          long latencyMillis, boolean rateLimited, Timestamp now) {
        return jdbcTemplate.update(
                "UPDATE calibration_experiment_metrics_daily SET attempts = attempts + 1, "
                        + "successes = successes + ?, failures = failures + ?, rate_limited = rate_limited + ?, "
                        + "total_latency_millis = total_latency_millis + ?, last_updated_at = ? "
                        + "WHERE experiment_id = ? AND variant = ? AND date = ?",
                success ? 1 : 0, success ? 0 : 1, rateLimited ? 1 : 0, latencyMillis, now,
                experimentId, variant, Date.valueOf(date));
    }

    private void recordWithRepository(String experimentId, String variant, LocalDate date,
                                      boolean success, long latencyMillis, boolean rateLimited) {
        CalibrationExperimentMetricEntity entity = repository.findByExperimentId(experimentId).stream()
                .filter(row -> variant.equals(row.getVariant()) && date.equals(row.getDate()))
                .findFirst()
                .orElseGet(() -> {
                    CalibrationExperimentMetricEntity created = new CalibrationExperimentMetricEntity();
                    created.setId(deterministicId(experimentId, variant, date));
                    created.setExperimentId(experimentId);
                    created.setVariant(variant);
                    created.setDate(date);
                    return created;
                });
        entity.setAttempts(entity.getAttempts() + 1);
        if (success) {
            entity.setSuccesses(entity.getSuccesses() + 1);
        } else {
            entity.setFailures(entity.getFailures() + 1);
        }
        if (rateLimited) {
            entity.setRateLimited(entity.getRateLimited() + 1);
        }
        entity.setTotalLatencyMillis(entity.getTotalLatencyMillis() + latencyMillis);
        entity.setLastUpdatedAt(LocalDateTime.now());
        repository.save(entity);
    }

    private void accumulate(String variant, long attempts, long successes, long failures,
                            long rateLimited, long totalLatencyMillis,
                            long[] control, long[] treatment, long[] observation) {
        long[] target = switch (normalizeVariant(variant)) {
            case CalibrationExperimentConstants.VARIANT_CONTROL -> control;
            case CalibrationExperimentConstants.VARIANT_TREATMENT -> treatment;
            case CalibrationExperimentConstants.VARIANT_OBSERVATION -> observation;
            default -> null;
        };
        if (target == null) {
            return;
        }
        target[0] += attempts;
        target[1] += successes;
        target[2] += failures;
        target[3] += rateLimited;
        target[4] += totalLatencyMillis;
    }

    private CalibrationExperimentMetrics.VariantMetrics toMetrics(String variant, long[] values) {
        return CalibrationExperimentMetrics.VariantMetrics.from(
                variant, values[0], values[1], values[2], values[3], values[4]);
    }

    private String normalizeVariant(String value) {
        if (value == null || value.isBlank()) {
            return CalibrationExperimentConstants.VARIANT_OBSERVATION;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return normalized.length() > 32 ? normalized.substring(0, 32) : normalized;
    }

    private String deterministicId(String experimentId, String variant, LocalDate date) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = (experimentId + "\u0000" + variant + "\u0000" + date)
                    .getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }
}
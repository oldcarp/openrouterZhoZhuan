package com.openrouter.relay.calibration;

import com.openrouter.relay.testsupport.SqliteTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class CalibrationExperimentObservationServiceTest {

    @TempDir
    Path tempDir;
    private JdbcTemplate jdbc;
    private CalibrationExperimentObservationService service;

    @BeforeEach
    void setUp() {
        jdbc = SqliteTestDatabase.jdbc(tempDir, "experiment-metrics.db");
        jdbc.execute("CREATE TABLE calibration_experiment_metrics_daily ("
                + "id TEXT PRIMARY KEY, experiment_id TEXT NOT NULL, variant TEXT NOT NULL, date DATE NOT NULL, "
                + "attempts INTEGER NOT NULL, successes INTEGER NOT NULL, failures INTEGER NOT NULL, "
                + "rate_limited INTEGER NOT NULL, total_latency_millis INTEGER NOT NULL, "
                + "last_updated_at TIMESTAMP NOT NULL)");
        service = new CalibrationExperimentObservationService(jdbc, mock(CalibrationExperimentMetricRepository.class));
    }

    @Test
    void aggregatesControlAndTreatmentAttemptsAtomically() {
        service.recordAttempt("exp-1", "CONTROL", true, 100L, null, null);
        service.recordAttempt("exp-1", "CONTROL", false, 300L, "rate_limited", 429);
        service.recordAttempt("exp-1", "TREATMENT", true, 120L, null, null);
        service.recordAttempt("exp-1", "TREATMENT", false, 280L, "upstream_error", 502);

        CalibrationExperimentMetrics metrics = service.metrics("exp-1");

        assertThat(metrics.control().attempts()).isEqualTo(2);
        assertThat(metrics.control().successes()).isEqualTo(1);
        assertThat(metrics.control().failures()).isEqualTo(1);
        assertThat(metrics.control().rateLimited()).isEqualTo(1);
        assertThat(metrics.control().failureRate()).isEqualTo(0.5D);
        assertThat(metrics.control().rateLimitRate()).isEqualTo(0.5D);
        assertThat(metrics.control().averageLatencyMillis()).isEqualTo(200.0D);
        assertThat(metrics.treatment().attempts()).isEqualTo(2);
        assertThat(metrics.treatment().successRate()).isEqualTo(0.5D);
        assertThat(metrics.treatment().rateLimitRate()).isZero();
        assertThat(metrics.observation().attempts()).isZero();

        Integer rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM calibration_experiment_metrics_daily WHERE experiment_id = ?",
                Integer.class, "exp-1");
        assertThat(rows).isEqualTo(2);
    }

    @Test
    void ignoresIncompleteAssignmentsAndUnknownVariants() {
        service.recordAttempt(null, "CONTROL", true, 10L, null, null);
        service.recordAttempt("exp-2", "OTHER", true, 10L, null, null);

        CalibrationExperimentMetrics metrics = service.metrics("exp-2");

        assertThat(metrics.control().attempts()).isZero();
        assertThat(metrics.observation().attempts()).isZero();
        Integer rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM calibration_experiment_metrics_daily", Integer.class);
        assertThat(rows).isEqualTo(1);
    }
}
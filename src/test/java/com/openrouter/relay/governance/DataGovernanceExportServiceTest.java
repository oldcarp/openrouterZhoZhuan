package com.openrouter.relay.governance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.testsupport.SqliteTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataGovernanceExportServiceTest {

    @TempDir
    Path tempDir;
    private JdbcTemplate jdbc;
    private DataGovernanceExportService service;

    @BeforeEach
    void setUp() {
        jdbc = SqliteTestDatabase.jdbc(tempDir, "export.db");
        jdbc.execute("CREATE TABLE management_audit (id INTEGER PRIMARY KEY, actor_user_id TEXT, actor_api_key_id TEXT, action TEXT, target_type TEXT, target_id TEXT, detail_json TEXT, created_at TIMESTAMP)");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO management_audit VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                1, "u1", "k1", "=SUM(A1)", "MODEL", "m1", "{\"note\":\"comma, quote \\\"\"}", Timestamp.valueOf(now));
        jdbc.update("INSERT INTO management_audit VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                2, "u2", "k2", "policy.upsert", "POLICY", "p1", "line1\nline2", Timestamp.valueOf(now.minusDays(2)));
        service = new DataGovernanceExportService(jdbc, new ObjectMapper());
    }

    @Test
    void exportsCsvWithFormulaProtectionAndDateFilter() {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        long count = service.export("audit", LocalDate.now(), LocalDate.now(), 10, "csv", output);

        String csv = output.toString(StandardCharsets.UTF_8);
        assertThat(count).isEqualTo(1);
        assertThat(csv).startsWith("\uFEFFid,actor_user_id");
        assertThat(csv).contains("\"'=SUM(A1)\"");
        assertThat(csv).doesNotContain("policy.upsert");
    }

    @Test
    void exportsJsonLinesAndHonorsLimit() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        long count = service.export("audit", LocalDate.now().minusDays(3), LocalDate.now(), 2, "jsonl", output);

        String[] lines = output.toString(StandardCharsets.UTF_8).trim().split("\n");
        assertThat(count).isEqualTo(2);
        assertThat(lines).hasSize(2);
        JsonNode first = new ObjectMapper().readTree(lines[0]);
        assertThat(first.get("id").asText()).isEqualTo("2");
        assertThat(first.get("action").asText()).isEqualTo("policy.upsert");
        JsonNode second = new ObjectMapper().readTree(lines[1]);
        assertThat(second.get("id").asText()).isEqualTo("1");
        assertThat(second.get("action").asText()).isEqualTo("=SUM(A1)");
    }

    @Test
    void validatesDatasetRangeLimitAndFormat() {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertThatThrownBy(() -> service.export("unknown", LocalDate.now(), LocalDate.now(), 10, "csv", output))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.export("audit", LocalDate.now(), LocalDate.now().minusDays(1), 10, "csv", output))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.export("audit", LocalDate.now(), LocalDate.now(), 100_001, "csv", output))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.export("audit", LocalDate.now(), LocalDate.now(), 10, "xml", output))
                .isInstanceOf(ApiException.class);
    }
}
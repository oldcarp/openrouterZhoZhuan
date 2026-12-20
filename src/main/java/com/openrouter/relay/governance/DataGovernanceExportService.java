package com.openrouter.relay.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.exception.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class DataGovernanceExportService {

    private static final int DEFAULT_LIMIT = 10_000;
    private static final int MAX_LIMIT = 100_000;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public DataGovernanceExportService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public long export(String rawDataset, LocalDate from, LocalDate to, Integer requestedLimit,
                       String rawFormat, OutputStream output) {
        GovernanceDataset dataset = parseDataset(rawDataset);
        if (from == null || to == null) {
            throw ApiException.badRequest("from 和 to 不能为空");
        }
        if (from.isAfter(to)) {
            throw ApiException.badRequest("from 不能晚于 to");
        }
        int limit = requestedLimit == null || requestedLimit <= 0 ? DEFAULT_LIMIT : requestedLimit;
        if (limit > MAX_LIMIT) {
            throw ApiException.badRequest("limit 不能超过 100000");
        }
        ExportFormat format = parseFormat(rawFormat);
        List<String> columns = dataset.exportColumns();
        String sql = "SELECT " + String.join(", ", columns) + " FROM " + dataset.tableName()
                + " WHERE " + dataset.timeColumn() + " >= ? AND " + dataset.timeColumn() + " < ?"
                + " ORDER BY " + dataset.timeColumn() + ", id LIMIT ?";
        Object start = startParameter(dataset, from);
        Object end = endParameter(dataset, to);
        try {
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
            if (format == ExportFormat.CSV) {
                writer.write('\uFEFF');
                writer.write(String.join(",", columns));
                writer.write("\r\n");
            }
            Long count = jdbcTemplate.query(connection -> {
                PreparedStatement statement = connection.prepareStatement(sql);
                statement.setObject(1, start);
                statement.setObject(2, end);
                statement.setInt(3, limit);
                return statement;
            }, (ResultSetExtractor<Long>) rs -> writeRows(rs, columns, format, writer));
            writer.flush();
            return count == null ? 0L : count;
        } catch (IOException exception) {
            throw new IllegalStateException("治理数据导出写入失败", exception);
        }
    }

    private long writeRows(ResultSet rs, List<String> columns, ExportFormat format,
                           BufferedWriter writer) throws SQLException {
        long count = 0L;
        try {
            while (rs.next()) {
                if (format == ExportFormat.CSV) {
                    writeCsvRow(rs, columns, writer);
                } else {
                    writeJsonLine(rs, columns, writer);
                }
                count++;
            }
            return count;
        } catch (IOException exception) {
            throw new IllegalStateException("治理数据导出写入失败", exception);
        }
    }

    private void writeCsvRow(ResultSet rs, List<String> columns, BufferedWriter writer) throws SQLException, IOException {
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                writer.write(',');
            }
            writer.write(csvEscape(formatValue(rs.getObject(i + 1))));
        }
        writer.write("\r\n");
    }

    private void writeJsonLine(ResultSet rs, List<String> columns, BufferedWriter writer) throws SQLException, IOException {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < columns.size(); i++) {
            row.put(columns.get(i), formatValue(rs.getObject(i + 1)));
        }
        writer.write(objectMapper.writeValueAsString(row));
        writer.write('\n');
    }

    private String csvEscape(String value) {
        if (value == null) {
            return "";
        }
        String safe = value;
        if (!safe.isEmpty() && "=+-@".indexOf(safe.charAt(0)) >= 0) {
            safe = "'" + safe;
        }
        return "\"" + safe.replace("\"", "\"\"") + "\"";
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

    private Object startParameter(GovernanceDataset dataset, LocalDate from) {
        return dataset.dateOnly()
                ? Date.valueOf(from) : Timestamp.valueOf(from.atStartOfDay());
    }

    private Object endParameter(GovernanceDataset dataset, LocalDate to) {
        LocalDate endExclusive = to.plusDays(1);
        return dataset.dateOnly()
                ? Date.valueOf(endExclusive) : Timestamp.valueOf(endExclusive.atStartOfDay());
    }

    private GovernanceDataset parseDataset(String rawDataset) {
        if (rawDataset == null || rawDataset.isBlank()) {
            throw ApiException.badRequest("dataset 不能为空");
        }
        try {
            return GovernanceDataset.valueOf(rawDataset.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw ApiException.badRequest("不支持的 dataset");
        }
    }

    private ExportFormat parseFormat(String rawFormat) {
        if (rawFormat == null || rawFormat.isBlank()) {
            return ExportFormat.CSV;
        }
        try {
            return ExportFormat.valueOf(rawFormat.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw ApiException.badRequest("format 仅支持 csv 或 jsonl");
        }
    }

    private enum ExportFormat {
        CSV,
        JSONL
    }
}
package com.openrouter.relay.testsupport;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Path;

public final class SqliteTestDatabase {

    private SqliteTestDatabase() {
    }

    public static JdbcTemplate jdbc(Path directory, String fileName) {
        String absolutePath = directory.resolve(fileName).toAbsolutePath().toString();
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.sqlite.JDBC");
        dataSource.setUrl("jdbc:sqlite:" + absolutePath + "?journal_mode=WAL&busy_timeout=5000");
        return new JdbcTemplate(dataSource);
    }
}
package com.openrouter.relay.coordination;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 基于共享关系数据库的租约锁。要求各实例连接同一个 PostgreSQL 数据库；
 * 默认 SQLite 单机模式也使用同一张表，行为和单实例一致。
 */
public class JdbcLeaseLockManager extends AbstractLeaseLockManager {

    private static final int MAX_KEY_LENGTH = 191;

    private final JdbcTemplate jdbcTemplate;

    public JdbcLeaseLockManager(JdbcTemplate jdbcTemplate, String instanceId) {
        super(instanceId);
        this.jdbcTemplate = jdbcTemplate;
        ensureSchema();
    }

    @Override
    protected boolean tryAcquireOnce(String rawKey, String owner, long expiresAt) {
        String key = storageKey(rawKey);
        Long currentExpiry = jdbcTemplate.query(
                "SELECT expires_at FROM relay_locks WHERE lock_key = ?",
                resultSet -> resultSet.next() ? resultSet.getLong(1) : null,
                key);
        long now = now();
        if (currentExpiry != null && currentExpiry > now) {
            return false;
        }
        if (currentExpiry != null) {
            return jdbcTemplate.update(
                    "UPDATE relay_locks SET owner_id = ?, expires_at = ? "
                            + "WHERE lock_key = ? AND expires_at <= ?",
                    owner, expiresAt, key, now) == 1;
        }
        try {
            return jdbcTemplate.update(
                    "INSERT INTO relay_locks(lock_key, owner_id, expires_at) VALUES (?, ?, ?)",
                    key, owner, expiresAt) == 1;
        } catch (DataAccessException race) {
            return false;
        }
    }

    @Override
    protected boolean renewOnce(String rawKey, String owner, long expiresAt) {
        return jdbcTemplate.update(
                "UPDATE relay_locks SET expires_at = ? "
                        + "WHERE lock_key = ? AND owner_id = ? AND expires_at > ?",
                expiresAt, storageKey(rawKey), owner, now()) == 1;
    }

    @Override
    protected boolean releaseOnce(String rawKey, String owner) {
        return jdbcTemplate.update(
                "DELETE FROM relay_locks WHERE lock_key = ? AND owner_id = ?",
                storageKey(rawKey), owner) == 1;
    }

    public int purgeExpired() {
        return jdbcTemplate.update("DELETE FROM relay_locks WHERE expires_at <= ?", now());
    }

    private String storageKey(String key) {
        if (key.length() <= MAX_KEY_LENGTH) {
            return key;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String hash = HexFormat.of().formatHex(digest.digest(key.getBytes(StandardCharsets.UTF_8)));
            return "sha256:" + hash;
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private void ensureSchema() {
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS relay_locks ("
                + "lock_key VARCHAR(191) PRIMARY KEY, "
                + "owner_id VARCHAR(191) NOT NULL, "
                + "expires_at BIGINT NOT NULL)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_relay_locks_expires "
                + "ON relay_locks(expires_at)");
    }
}
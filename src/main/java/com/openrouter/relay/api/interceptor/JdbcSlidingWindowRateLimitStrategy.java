package com.openrouter.relay.api.interceptor;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.coordination.LeaseLockManager;
import com.openrouter.relay.model.ApiKeyEntity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;

/**
 * 基于共享数据库的一分钟滑动窗口限流。支持出口 IP 和单独 API Key 两个维度，
 * 计数与写入由共享租约串行化，保证多实例合计一致。
 */
public class JdbcSlidingWindowRateLimitStrategy implements RateLimitStrategy, ApiKeyRateLimitStrategy {

    private static final long WINDOW_MILLIS = 60_000L;

    private final JdbcTemplate jdbcTemplate;
    private final LeaseLockManager lockManager;
    private final Duration leaseDuration;
    private final Duration waitTimeout;

    public JdbcSlidingWindowRateLimitStrategy(JdbcTemplate jdbcTemplate,
                                               LeaseLockManager lockManager,
                                               Duration leaseDuration,
                                               Duration waitTimeout) {
        this.jdbcTemplate = jdbcTemplate;
        this.lockManager = lockManager;
        this.leaseDuration = leaseDuration;
        this.waitTimeout = waitTimeout;
        ensureSchema();
    }

    @Override
    public void acquire(HttpServletRequest request, RelayProperties properties) {
        int limit = properties.getRateLimit().getIpRpm();
        if (limit <= 0) {
            return;
        }
        acquireBucket("ip:" + clientIp(request), limit, "出口 IP 请求频率超过限制");
    }

    @Override
    public void acquireApiKey(ApiKeyEntity apiKey, RelayProperties properties) {
        if (apiKey == null) {
            return;
        }
        int limit = apiKey.getRateLimitRpm() == null ? 0 : apiKey.getRateLimitRpm();
        if (limit <= 0) {
            return;
        }
        acquireBucket("api-key:" + apiKey.getId(), limit, "API Key 请求频率超过限制");
    }

    public int purgeExpired() {
        return jdbcTemplate.update("DELETE FROM relay_rate_limit_events WHERE event_time <= ?",
                System.currentTimeMillis() - WINDOW_MILLIS);
    }

    private void acquireBucket(String rawBucketKey, int limit, String rejectedMessage) {
        String bucketKey = bucketKey(rawBucketKey);
        LeaseLockManager.Lease lease = lockManager.acquire(
                "rate-limit:" + bucketKey, leaseDuration, waitTimeout);
        try {
            long now = System.currentTimeMillis();
            long cutoff = now - WINDOW_MILLIS;
            jdbcTemplate.update(
                    "DELETE FROM relay_rate_limit_events WHERE bucket_key = ? AND event_time <= ?",
                    bucketKey, cutoff);
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM relay_rate_limit_events "
                            + "WHERE bucket_key = ? AND event_time > ?",
                    Integer.class, bucketKey, cutoff);
            if (count != null && count >= limit) {
                throw RateLimitStrategy.rejected(rejectedMessage);
            }
            jdbcTemplate.update(
                    "INSERT INTO relay_rate_limit_events(event_id, bucket_key, event_time) VALUES (?, ?, ?)",
                    UUID.randomUUID().toString(), bucketKey, now);
        } finally {
            lease.close();
        }
    }

    private String bucketKey(String rawKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawKey.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private void ensureSchema() {
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS relay_rate_limit_events ("
                + "event_id VARCHAR(64) PRIMARY KEY, "
                + "bucket_key VARCHAR(191) NOT NULL, "
                + "event_time BIGINT NOT NULL)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_relay_rate_limit_bucket_time "
                + "ON relay_rate_limit_events(bucket_key, event_time)");
    }
}
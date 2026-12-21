package com.openrouter.relay.api.interceptor;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.coordination.JdbcLeaseLockManager;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.testsupport.SqliteTestDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcSlidingWindowRateLimitStrategyTest {

    @TempDir
    Path tempDir;

    @Test
    void sharesOneMinuteSlidingWindowAcrossTwoInstances() {
        JdbcTemplate jdbc = SqliteTestDatabase.jdbc(tempDir, "rate-limit.db");
        JdbcLeaseLockManager firstLocks = new JdbcLeaseLockManager(jdbc, "node-a");
        JdbcLeaseLockManager secondLocks = new JdbcLeaseLockManager(jdbc, "node-b");
        JdbcSlidingWindowRateLimitStrategy first = strategy(jdbc, firstLocks);
        JdbcSlidingWindowRateLimitStrategy second = strategy(jdbc, secondLocks);
        RelayProperties properties = new RelayProperties();
        properties.getRateLimit().setIpRpm(2);
        String clientIp = "203.0.113.8";

        try {
            first.acquire(request(clientIp), properties);
            first.acquire(request(clientIp), properties);

            assertThatThrownBy(() -> second.acquire(request(clientIp), properties))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("出口 IP");
            assertThatCode(() -> second.acquire(request("198.51.100.8"), properties))
                    .doesNotThrowAnyException();

            String storedBucket = jdbc.queryForObject(
                    "SELECT bucket_key FROM relay_rate_limit_events LIMIT 1", String.class);
            assertThat(storedBucket).hasSize(64).doesNotContain(clientIp);
        } finally {
            firstLocks.close();
            secondLocks.close();
        }
    }

    @Test
    void ignoresClientSuppliedForwardedForWhenCountingSharedIpWindow() {
        JdbcTemplate jdbc = SqliteTestDatabase.jdbc(tempDir, "rate-limit-spoof.db");
        JdbcLeaseLockManager locks = new JdbcLeaseLockManager(jdbc, "node-a");
        JdbcSlidingWindowRateLimitStrategy strategy = strategy(jdbc, locks);
        RelayProperties properties = new RelayProperties();
        properties.getRateLimit().setIpRpm(1);
        MockHttpServletRequest first = request("203.0.113.8");
        MockHttpServletRequest spoofed = request("203.0.113.8");
        spoofed.addHeader("X-Forwarded-For", "198.51.100.9");

        try {
            strategy.acquire(first, properties);
            assertThatThrownBy(() -> strategy.acquire(spoofed, properties))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("出口 IP");
        } finally {
            locks.close();
        }
    }

    @Test
    void enforcesPerApiKeyWindowAcrossInstances() {
        JdbcTemplate jdbc = SqliteTestDatabase.jdbc(tempDir, "key-rate-limit.db");
        JdbcLeaseLockManager firstLocks = new JdbcLeaseLockManager(jdbc, "node-a");
        JdbcLeaseLockManager secondLocks = new JdbcLeaseLockManager(jdbc, "node-b");
        JdbcSlidingWindowRateLimitStrategy first = strategy(jdbc, firstLocks);
        JdbcSlidingWindowRateLimitStrategy second = strategy(jdbc, secondLocks);
        RelayProperties properties = new RelayProperties();
        properties.getRateLimit().setIpRpm(0);
        ApiKeyEntity firstKey = apiKey("key-a", 1);
        ApiKeyEntity secondKey = apiKey("key-b", 1);

        try {
            first.acquireApiKey(firstKey, properties);

            assertThatThrownBy(() -> second.acquireApiKey(firstKey, properties))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("API Key");
            assertThatCode(() -> second.acquireApiKey(secondKey, properties)).doesNotThrowAnyException();
        } finally {
            firstLocks.close();
            secondLocks.close();
        }
    }

    private ApiKeyEntity apiKey(String id, int rateLimitRpm) {
        ApiKeyEntity key = new ApiKeyEntity();
        key.setId(id);
        key.setRateLimitRpm(rateLimitRpm);
        return key;
    }
    private JdbcSlidingWindowRateLimitStrategy strategy(JdbcTemplate jdbc, JdbcLeaseLockManager locks) {
        return new JdbcSlidingWindowRateLimitStrategy(jdbc, locks,
                Duration.ofSeconds(2), Duration.ofSeconds(2));
    }

    private MockHttpServletRequest request(String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(ip);
        return request;
    }
}
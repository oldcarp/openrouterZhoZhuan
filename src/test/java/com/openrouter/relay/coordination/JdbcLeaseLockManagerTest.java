package com.openrouter.relay.coordination;

import com.openrouter.relay.testsupport.SqliteTestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcLeaseLockManagerTest {

    @TempDir
    Path tempDir;

    private final List<JdbcLeaseLockManager> managers = new ArrayList<>();

    @AfterEach
    void closeManagers() {
        managers.forEach(JdbcLeaseLockManager::close);
    }

    @Test
    void onlyOneInstanceCanHoldTheSameLeaseAndReleaseAllowsTakeover() {
        JdbcLeaseLockManager first = manager("node-a");
        JdbcLeaseLockManager second = manager("node-b");

        LeaseLockManager.Lease lease = first.tryAcquire("session:s-1", Duration.ofSeconds(2)).orElseThrow();

        assertThat(second.tryAcquire("session:s-1", Duration.ofSeconds(2))).isEmpty();
        lease.close();
        LeaseLockManager.Lease takeover = second.tryAcquire("session:s-1", Duration.ofSeconds(2)).orElseThrow();
        assertThat(takeover.isHeld()).isTrue();
        takeover.close();
    }

    @Test
    void heartbeatKeepsLeaseAlivePastInitialTtl() throws Exception {
        JdbcLeaseLockManager first = manager("node-a");
        JdbcLeaseLockManager second = manager("node-b");

        LeaseLockManager.Lease lease = first.tryAcquire("session:heartbeat", Duration.ofMillis(250)).orElseThrow();
        Thread.sleep(700L);

        assertThat(lease.isHeld()).isTrue();
        assertThat(second.tryAcquire("session:heartbeat", Duration.ofMillis(250))).isEmpty();
        lease.close();
    }

    @Test
    void expiredLeaseFromCrashedInstanceCanBeTakenOver() {
        JdbcTemplate jdbc = database();
        JdbcLeaseLockManager manager = register(new JdbcLeaseLockManager(jdbc, "node-a"));
        jdbc.update("INSERT INTO relay_locks(lock_key, owner_id, expires_at) VALUES (?, ?, ?)",
                "session:crashed", "dead-node:lease", System.currentTimeMillis() - 1_000L);

        LeaseLockManager.Lease lease = manager.tryAcquire("session:crashed", Duration.ofSeconds(2)).orElseThrow();

        assertThat(lease.isHeld()).isTrue();
        lease.close();
    }

    @Test
    void longLockKeysAreHashedConsistentlyAcrossInstances() {
        JdbcLeaseLockManager first = manager("node-a");
        JdbcLeaseLockManager second = manager("node-b");
        String key = "session:" + "x".repeat(300);

        LeaseLockManager.Lease lease = first.tryAcquire(key, Duration.ofSeconds(2)).orElseThrow();

        assertThat(second.tryAcquire(key, Duration.ofSeconds(2))).isEmpty();
        lease.close();
    }

    @Test
    void purgesOnlyExpiredLocks() {
        JdbcTemplate jdbc = database();
        JdbcLeaseLockManager manager = register(new JdbcLeaseLockManager(jdbc, "node-a"));
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO relay_locks(lock_key, owner_id, expires_at) VALUES (?, ?, ?)",
                "expired", "dead", now - 100L);
        jdbc.update("INSERT INTO relay_locks(lock_key, owner_id, expires_at) VALUES (?, ?, ?)",
                "active", "live", now + 60_000L);

        assertThat(manager.purgeExpired()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM relay_locks", Integer.class)).isEqualTo(1);
    }

    @Test
    void distributedJobGuardAllowsOnlyOneInstance() {
        JdbcLeaseLockManager first = manager("node-a");
        JdbcLeaseLockManager second = manager("node-b");
        DistributedJobGuard guardA = new DistributedJobGuard(first, Duration.ofSeconds(2));
        DistributedJobGuard guardB = new DistributedJobGuard(second, Duration.ofSeconds(2));

        LeaseLockManager.Lease lease = guardA.tryAcquire("model-refresh").orElseThrow();

        assertThat(guardB.tryAcquire("model-refresh")).isEmpty();
        lease.close();
        LeaseLockManager.Lease next = guardB.tryAcquire("model-refresh").orElseThrow();
        next.close();
    }

    private JdbcLeaseLockManager manager(String instanceId) {
        return register(new JdbcLeaseLockManager(database(), instanceId));
    }

    private JdbcTemplate database() {
        return SqliteTestDatabase.jdbc(tempDir, "coordination.db");
    }

    private JdbcLeaseLockManager register(JdbcLeaseLockManager manager) {
        managers.add(manager);
        return manager;
    }
}
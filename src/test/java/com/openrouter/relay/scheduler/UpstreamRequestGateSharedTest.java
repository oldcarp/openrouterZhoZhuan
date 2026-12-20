package com.openrouter.relay.scheduler;

import com.openrouter.relay.coordination.JdbcLeaseLockManager;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.testsupport.SqliteTestDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UpstreamRequestGateSharedTest {

    @TempDir
    Path tempDir;

    @Test
    void enforcesOneGlobalConcurrencyBudgetAcrossTwoInstances() throws Exception {
        JdbcLeaseLockManager firstLocks = new JdbcLeaseLockManager(
                SqliteTestDatabase.jdbc(tempDir, "gate.db"), "node-a");
        JdbcLeaseLockManager secondLocks = new JdbcLeaseLockManager(
                SqliteTestDatabase.jdbc(tempDir, "gate.db"), "node-b");
        UpstreamRequestGate first = gate(firstLocks);
        UpstreamRequestGate second = gate(secondLocks);
        try {
            AutoCloseable firstPermit = first.acquire();

            assertThatThrownBy(second::acquire)
                    .isInstanceOf(ApiException.class)
                    .satisfies(error -> org.assertj.core.api.Assertions.assertThat(
                            ((ApiException) error).getStatus().value()).isEqualTo(503));

            firstPermit.close();
            AutoCloseable secondPermit = second.acquire();
            secondPermit.close();
        } finally {
            firstLocks.close();
            secondLocks.close();
        }
    }

    private UpstreamRequestGate gate(JdbcLeaseLockManager locks) {
        return new UpstreamRequestGate(1, new SimpleMeterRegistry(), locks,
                Duration.ofSeconds(2), Duration.ofMillis(120));
    }
}
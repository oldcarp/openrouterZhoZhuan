package com.openrouter.relay.scheduler;

import com.openrouter.relay.exception.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class UpstreamRequestGateTest {

    @Test
    void rejectsWhenConcurrencyLimitIsReached() throws Exception {
        UpstreamRequestGate gate = new UpstreamRequestGate(1, new SimpleMeterRegistry());
        AutoCloseable first = gate.acquire();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch attempted = new CountDownLatch(1);
        CountDownLatch rejected = new CountDownLatch(1);
        List<Throwable> errors = new ArrayList<>();
        executor.submit(() -> {
            try {
                gate.acquire();
            } catch (Throwable error) {
                errors.add(error);
                rejected.countDown();
            } finally {
                attempted.countDown();
            }
        });

        assertThat(attempted.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(rejected.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0)).isInstanceOf(ApiException.class);
        first.close();
        executor.shutdownNow();
    }

    @Test
    void closingPermitTwiceReleasesOnlyOnce() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        UpstreamRequestGate gate = new UpstreamRequestGate(1, registry);
        AutoCloseable permit = gate.acquire();
        permit.close();
        permit.close();

        assertThat(registry.get("relay.upstream.queue.size").gauge().value()).isEqualTo(1.0);
    }
}

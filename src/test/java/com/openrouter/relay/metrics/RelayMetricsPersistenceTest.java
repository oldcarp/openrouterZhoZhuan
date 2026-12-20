package com.openrouter.relay.metrics;

import com.openrouter.relay.operations.OperationalMetricsRecorder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RelayMetricsPersistenceTest {

    @Test
    void forwardsMetricEventsToOperationalRecorder() {
        OperationalMetricsRecorder recorder = mock(OperationalMetricsRecorder.class);
        RelayMetrics metrics = new RelayMetrics(new SimpleMeterRegistry(), recorder);

        metrics.recordEntryRequest();
        metrics.recordRateLimit();
        metrics.recordQueueRejected();
        metrics.recordChat("model-a", false);
        metrics.recordUpstreamAttempt("model-a", true);
        metrics.recordSwitch("a", "b");
        metrics.recordRateLimitCooldown("model-a");
        metrics.recordUpstreamBackoff("model-a");

        verify(recorder).incrementEntryRequests();
        verify(recorder).incrementRateLimited();
        verify(recorder).incrementQueueRejected();
        verify(recorder).recordChat(false);
        verify(recorder).recordUpstreamAttempt(true);
        verify(recorder).incrementSwitch();
        verify(recorder).incrementRateLimitCooldown();
        verify(recorder).incrementUpstreamBackoff();
    }
}
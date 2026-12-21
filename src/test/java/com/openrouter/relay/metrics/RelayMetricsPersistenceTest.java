package com.openrouter.relay.metrics;

import com.openrouter.relay.operations.OperationalMetricsRecorder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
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

    @Test
    void exposesCalibrationExperimentPrometheusMeters() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RelayMetrics metrics = new RelayMetrics(registry);

        metrics.recordCalibrationExperimentStarted("exp-1", "CANARY");
        assertThat(registry.get("relay.calibration.experiment.running").gauge().value()).isEqualTo(1.0D);
        metrics.recordCalibrationExperimentAttempt("exp-1", "TREATMENT", false, 250L, true);
        metrics.recordCalibrationExperimentAttempt("exp-1", "TREATMENT", true, 350L, false);
        metrics.recordCalibrationExperimentPlan("scheduled_start", "RUNNING");
        metrics.recordCalibrationExperimentTransition("exp-1", "CANARY", "ROLLED_BACK",
                "guardrail_breach", "rollback");

        assertThat(registry.get("relay.calibration.experiment.running").gauge().value()).isZero();
        assertThat(registry.get("relay.calibration.experiment.attempts")
                .tags("experiment", "exp-1", "variant", "TREATMENT", "result", "failure")
                .counter().count()).isEqualTo(1.0D);
        assertThat(registry.get("relay.calibration.experiment.attempts")
                .tags("experiment", "exp-1", "variant", "TREATMENT", "result", "success")
                .counter().count()).isEqualTo(1.0D);
        assertThat(registry.get("relay.calibration.experiment.rate_limited")
                .tags("experiment", "exp-1", "variant", "TREATMENT")
                .counter().count()).isEqualTo(1.0D);
        assertThat(registry.get("relay.calibration.experiment.attempt.latency")
                .tags("experiment", "exp-1", "variant", "TREATMENT", "result", "failure")
                .timer().count()).isEqualTo(1L);
        assertThat(registry.get("relay.calibration.experiment.transitions")
                .tags("experiment", "exp-1", "mode", "CANARY", "status", "ROLLED_BACK",
                        "outcome", "guardrail_breach", "action", "rollback")
                .counter().count()).isEqualTo(1.0D);
        assertThat(registry.get("relay.calibration.experiment.plan.events")
                .tags("action", "scheduled_start", "status", "RUNNING")
                .counter().count()).isEqualTo(1.0D);
    }
}
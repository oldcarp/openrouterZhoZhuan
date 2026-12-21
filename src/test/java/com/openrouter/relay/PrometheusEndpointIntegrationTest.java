package com.openrouter.relay;

import com.openrouter.relay.metrics.RelayMetrics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

@AutoConfigureObservability
@SpringBootTest(classes = RelayApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:sqlite:target/prometheus-test-relay.db",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "relay.refresh.enabled=false",
                "management.defaults.metrics.export.enabled=true"
        })
class PrometheusEndpointIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private RelayMetrics relayMetrics;

    @Test
    void exposesPrometheusMetricsWithGatewayAndAlertCounters() {
        relayMetrics.recordEntryRequest();
        relayMetrics.recordUpstreamAttempt("model-test", false);
        relayMetrics.recordCalibrationExperimentStarted("exp-prom", "CANARY");
        relayMetrics.recordCalibrationExperimentAttempt("exp-prom", "CONTROL", true, 120L, false);
        relayMetrics.recordCalibrationExperimentPlan("create", "PENDING");
        relayMetrics.recordCalibrationExperimentTransition("exp-prom", "CANARY", "COMPLETED",
                "candidate_eligible_for_review", "complete");

        ResponseEntity<String> response = restTemplate.getForEntity(
                "http://127.0.0.1:" + port + "/actuator/prometheus", String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody())
                .contains("relay_entry_requests_total")
                .contains("relay_upstream_attempts_total")
                .contains("relay_alert_active")
                .contains("relay_calibration_experiment_running")
                .contains("relay_calibration_experiment_attempts_total")
                .contains("relay_calibration_experiment_transitions_total")
                .contains("relay_calibration_experiment_plan_events_total");
    }

    @Test
    void exposesBuildInfoForReleaseVerification() {
        ResponseEntity<String> response = restTemplate.getForEntity(
                "http://127.0.0.1:" + port + "/actuator/info", String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody())
                .contains("\"build\"")
                .contains("\"artifact\":\"openrouter-relay\"")
                .contains("\"version\"");
    }
}

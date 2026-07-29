package com.opspilot.observability.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.diagnosis.dto.DiagnosisStatus;
import com.opspilot.diagnosis.exception.AgentClientException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OpsPilotMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final OpsPilotMetrics metrics = new OpsPilotMetrics(registry);

    @Test
    void records_alert_counters_with_service_and_environment_tags() {
        IncomingAlert alert = IncomingAlert.sample("checkout", "demo", "HighLatency", Map.of("zone", "local"));

        metrics.recordAlertReceived(alert);
        metrics.recordAlertSuppressed(AlertDecision.DUPLICATE, alert);

        assertThat(registry.find("opspilot_alerts_received").tag("service", "checkout").counter().count())
            .isEqualTo(1);
        assertThat(registry.find("opspilot_alerts_suppressed").tag("decision", "DUPLICATE").counter().count())
            .isEqualTo(1);
    }

    @Test
    void records_diagnosis_duration_model_state_and_kafka_lag() {
        String result = metrics.recordDiagnosis(DiagnosisStatus.SUCCEEDED, () -> "ok");
        metrics.updateKafkaConsumerLag("alert.accepted.v1", "opspilot-diagnosis", 7);

        assertThat(result).isEqualTo("ok");
        assertThat(registry.find("opspilot_diagnosis_duration").tag("status", "SUCCEEDED").timer().count())
            .isEqualTo(1);
        assertThat(registry.find("opspilot_kafka_consumer_lag").gauge().value())
            .isEqualTo(7);
    }

    @Test
    void model_metrics_track_inflight_and_failures_even_when_call_throws() {
        assertThat(registry.find("opspilot_model_inflight").gauge().value()).isZero();

        assertThatThrownBy(() -> metrics.recordModelCall(() -> {
            assertThat(registry.find("opspilot_model_inflight").gauge().value()).isEqualTo(1);
            throw new AgentClientException("model timeout", 504, true, new RuntimeException("timeout"));
        })).isInstanceOf(AgentClientException.class);

        assertThat(registry.find("opspilot_model_inflight").gauge().value()).isZero();
        assertThat(registry.find("opspilot_model_failures").counter().count()).isEqualTo(1);
    }
}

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
        metrics.recordAlertSuppressed(AlertDecision.PENDING, alert);
        metrics.recordAlertBackfillFailure(alert);
        metrics.recordAlertStatsRecordFailure(alert);
        metrics.updateAlertStatsPending(5L);
        metrics.recordAlertStatsFlushed(3, 12L, java.time.Duration.ofSeconds(8));
        metrics.recordAlertStatsFlushFailure("persist", new IllegalStateException("db error"));

        assertThat(registry.find("opspilot_alerts_received").tag("service", "checkout").counter().count())
            .isEqualTo(1);
        assertThat(registry.find("opspilot_alerts_suppressed").tag("decision", "DUPLICATE").counter().count())
            .isEqualTo(1);
        assertThat(registry.find("opspilot_alerts_suppressed").tag("decision", "PENDING").counter().count())
            .isEqualTo(1);
        assertThat(registry.find("opspilot_alerts_backfill_failures").tag("service", "checkout").counter().count())
            .isEqualTo(1);
        assertThat(registry.find("opspilot_alert_stats_record_failures").tag("service", "checkout").counter().count())
            .isEqualTo(1);
        assertThat(registry.find("opspilot_alert_stats_pending").gauge().value()).isEqualTo(5.0);
        assertThat(registry.find("opspilot_alert_stats_flushed_alerts").counter().count()).isEqualTo(3.0);
        assertThat(registry.find("opspilot_alert_stats_flushed_increments").counter().count()).isEqualTo(12.0);
        assertThat(registry.find("opspilot_alert_stats_lag").timer().count()).isEqualTo(1L);
        assertThat(registry.find("opspilot_alert_stats_flush_failures")
            .tag("stage", "persist")
            .tag("exception", "IllegalStateException")
            .counter()
            .count()).isEqualTo(1.0);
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

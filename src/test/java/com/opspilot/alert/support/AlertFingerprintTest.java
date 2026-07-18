package com.opspilot.alert.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.alert.dto.IncomingAlert;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AlertFingerprintTest {

    @Test
    void fingerprint_is_stable_when_label_order_changes() {
        var first = IncomingAlert.sample(
            "checkout",
            "prod",
            "HighLatency",
            Map.of("zone", "cn-a", "instance", "10.0.0.1")
        );
        var second = IncomingAlert.sample(
            "checkout",
            "prod",
            "HighLatency",
            new LinkedHashMap<>(Map.of("instance", "10.0.0.1", "zone", "cn-a"))
        );

        assertThat(AlertFingerprint.from(first)).isEqualTo(AlertFingerprint.from(second));
    }

    @Test
    void fingerprint_changes_when_a_stable_dimension_changes() {
        var base = IncomingAlert.sample(
            "checkout", "prod", "HighLatency", Map.of("zone", "cn-a")
        );

        assertThat(AlertFingerprint.from(base)).isNotEqualTo(AlertFingerprint.from(
            IncomingAlert.sample("checkout", "staging", "HighLatency", Map.of("zone", "cn-a"))
        ));
        assertThat(AlertFingerprint.from(base)).isNotEqualTo(AlertFingerprint.from(
            IncomingAlert.sample("checkout", "prod", "HighErrorRate", Map.of("zone", "cn-a"))
        ));
        assertThat(AlertFingerprint.from(base)).isNotEqualTo(AlertFingerprint.from(
            IncomingAlert.sample("checkout", "prod", "HighLatency", Map.of("zone", "cn-b"))
        ));
    }

    @Test
    void fingerprint_ignores_volatile_labels() {
        var first = IncomingAlert.sample(
            "checkout",
            "prod",
            "HighLatency",
            Map.of("zone", "cn-a", "pod", "checkout-6d4c", "timestamp", "2026-07-13T10:00:00Z")
        );
        var second = IncomingAlert.sample(
            "checkout",
            "prod",
            "HighLatency",
            Map.of("zone", "cn-a", "pod", "checkout-9bd7", "timestamp", "2026-07-13T10:05:00Z")
        );

        assertThat(AlertFingerprint.from(first)).isEqualTo(AlertFingerprint.from(second));
    }
}

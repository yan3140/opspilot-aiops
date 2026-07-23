package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.support.AlertFingerprint;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AlertProfileBuilderTest {

    @Test
    void builds_small_profile_from_alert_entity() {
        var alert = new AlertEntity(new AlertFingerprint("abc"), new IncomingAlert(
            "checkout", "prod", "HighLatency", Map.of("severity", "critical")
        ));

        var profile = new AlertProfileBuilder().build(alert);

        assertThat(profile.service()).isEqualTo("checkout");
        assertThat(profile.environment()).isEqualTo("prod");
        assertThat(profile.labels()).containsEntry("severity", "critical");
        assertThat(java.time.Duration.between(profile.windowStart(), profile.windowEnd()).toMinutes()).isEqualTo(12);
    }
}

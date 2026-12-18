package com.opspilot.alert.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertStatDelta;
import com.opspilot.alert.dto.AlertSuppressionResult;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class AlertSuppressionContractTest {

    @Test
    void properties_apply_safe_defaults_when_fields_are_null_or_blank() {
        AlertSuppressionProperties properties = new AlertSuppressionProperties(null, null, null, " ", null, " ");

        assertThat(properties.requestsPerSecondLimit()).isEqualTo(1_000);
        assertThat(properties.pendingLease()).isEqualTo(Duration.ofSeconds(15));
        assertThat(properties.confirmedTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.rateKeyPrefix()).isEqualTo("opspilot:alerts:rate:");
        assertThat(properties.stateKeyPrefix()).isEqualTo("opspilot:alerts:v2:state:");
        assertThat(properties.statsKeyPrefix()).isEqualTo("opspilot:alerts:v2:stats:");
        assertThat(properties.statsCountsKey()).isEqualTo("opspilot:alerts:v2:stats:counts");
        assertThat(properties.statsLastSeenKey()).isEqualTo("opspilot:alerts:v2:stats:last_seen");
        assertThat(properties.statsDirtyKey()).isEqualTo("opspilot:alerts:v2:stats:dirty");
    }

    @Test
    void properties_reject_non_positive_limit_or_ttl() {
        assertThatThrownBy(() -> new AlertSuppressionProperties(0, Duration.ofSeconds(15), Duration.ofMinutes(5), null, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AlertSuppressionProperties(10, Duration.ZERO, Duration.ofMinutes(5), null, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AlertSuppressionProperties(10, Duration.ofSeconds(15), Duration.ofSeconds(-1), null, null, null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void flush_properties_apply_defaults_and_reject_invalid_values() {
        AlertStatsFlushProperties defaults = new AlertStatsFlushProperties(null, null, null, null);
        assertThat(defaults.enabled()).isTrue();
        assertThat(defaults.interval()).isEqualTo(Duration.ofSeconds(15));
        assertThat(defaults.batchSize()).isEqualTo(100);
        assertThat(defaults.maxBatchesPerRun()).isEqualTo(10);

        assertThatThrownBy(() -> new AlertStatsFlushProperties(true, Duration.ZERO, 100, 10))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AlertStatsFlushProperties(true, Duration.ofSeconds(15), 0, 10))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AlertStatsFlushProperties(true, Duration.ofSeconds(15), 100, 0))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void suppression_result_and_stat_delta_enforce_invariants() {
        assertThatThrownBy(() -> new AlertSuppressionResult(AlertDecision.ACCEPTED, 1, 1000, " ", null, true))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AlertSuppressionResult(AlertDecision.DUPLICATE, 2, 1000, null, null, true))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AlertSuppressionResult(null, 1, 1000, null, null, true))
            .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new AlertStatDelta(null, 1, Instant.now()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AlertStatDelta(1L, 0, Instant.now()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AlertStatDelta(1L, 1, null))
            .isInstanceOf(IllegalArgumentException.class);
    }
}

package com.opspilot.event.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.util.backoff.BackOffExecution;

class KafkaErrorConfigurationTest {

    @Test
    void retries_three_times_after_one_two_and_four_seconds() {
        BackOffExecution execution = new KafkaErrorConfiguration().retryBackOff().start();

        assertThat(execution.nextBackOff()).isEqualTo(1_000L);
        assertThat(execution.nextBackOff()).isEqualTo(2_000L);
        assertThat(execution.nextBackOff()).isEqualTo(4_000L);
        assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
    }
}

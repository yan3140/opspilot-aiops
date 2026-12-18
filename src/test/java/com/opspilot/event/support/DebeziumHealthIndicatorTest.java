package com.opspilot.event.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.web.client.RestOperations;

class DebeziumHealthIndicatorTest {

    private final RestOperations client = mock(RestOperations.class);
    private final DebeziumHealthIndicator health = new DebeziumHealthIndicator(client, "http://connect/", "outbox");

    @Test
    void running_connector_with_failed_task_is_down() {
        assertStatus("RUNNING", "[{\"id\":0,\"state\":\"FAILED\"}]", Status.DOWN);
    }

    @Test
    void running_connector_without_tasks_is_down() {
        assertStatus("RUNNING", "[]", Status.DOWN);
    }

    @Test
    void paused_connector_is_down() {
        assertStatus("PAUSED", "[{\"id\":0,\"state\":\"RUNNING\"}]", Status.DOWN);
    }

    @Test
    void all_running_is_up() {
        assertStatus("RUNNING", "[{\"id\":0,\"state\":\"RUNNING\"}]", Status.UP);
    }

    @Test
    void connection_failure_is_down_without_exposing_secrets() {
        when(client.getForObject("http://connect/connectors/outbox/status", String.class))
            .thenThrow(new IllegalStateException("password=must-not-leak"));
        var result = health.health();
        assertThat(result.getStatus()).isEqualTo(Status.DOWN);
        assertThat(result.getDetails().toString()).doesNotContain("must-not-leak");
    }

    @Test
    void invalid_response_is_down() {
        when(client.getForObject("http://connect/connectors/outbox/status", String.class)).thenReturn("invalid");
        assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
    }

    private void assertStatus(String connector, String tasks, Status expected) {
        when(client.getForObject("http://connect/connectors/outbox/status", String.class))
            .thenReturn("{\"connector\":{\"state\":\"" + connector + "\"},\"tasks\":" + tasks + "}");
        assertThat(health.health().getStatus()).isEqualTo(expected);
    }
}

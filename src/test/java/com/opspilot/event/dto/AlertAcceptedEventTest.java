package com.opspilot.event.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AlertAcceptedEventTest {

    @Test
    void creates_a_unique_event_id_and_preserves_alert_routing_fields() {
        AlertAcceptedEvent first = AlertAcceptedEvent.create(42L, "checkout");
        AlertAcceptedEvent second = AlertAcceptedEvent.create(42L, "checkout");

        assertThat(first.eventId()).isNotEqualTo(second.eventId());
        assertThat(first.toPayload())
            .containsEntry("eventId", first.eventId().toString())
            .containsEntry("alertId", 42L)
            .containsEntry("service", "checkout");
    }
}

package com.opspilot.event.entity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OutboxEventEntityTest {

    @Test
    void marks_the_event_as_published_without_depending_on_the_alert_entity() {
        OutboxEventEntity event = OutboxEventEntity.alertAccepted(42L, "checkout");

        assertThat(event.publishedAt()).isNull();

        event.markPublished();

        assertThat(event.publishedAt()).isNotNull();
        assertThat(event.payload())
            .containsEntry("alertId", 42L)
            .containsEntry("service", "checkout");
    }
}

package com.opspilot.event.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.opspilot.event.config.KafkaTopics;
import com.opspilot.event.entity.OutboxEventEntity;
import com.opspilot.event.repository.OutboxEventRepository;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

@ExtendWith(MockitoExtension.class)
class OutboxPublisherServiceImplTest {

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @InjectMocks
    private OutboxPublisherServiceImpl outboxPublisher;

    @Test
    void marks_an_event_published_only_after_kafka_acknowledges_it() throws Exception {
        OutboxEventEntity event = mock(OutboxEventEntity.class);
        when(event.service()).thenReturn("checkout");
        when(event.payload()).thenReturn(Map.of("eventId", "event-1", "alertId", 42, "service", "checkout"));
        when(outboxEventRepository.claimUnpublished(100)).thenReturn(List.of(event));
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
            .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        outboxPublisher.publishPending();

        verify(event).markPublished();
        verify(outboxEventRepository).updateById(event);
        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(eq(KafkaTopics.ALERT_ACCEPTED), eq("checkout"), payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
            .contains("\"eventId\":\"event-1\"")
            .contains("\"alertId\":42");
    }

    @Test
    void leaves_an_event_unpublished_when_kafka_send_fails() throws Exception {
        OutboxEventEntity event = mock(OutboxEventEntity.class);
        when(event.service()).thenReturn("checkout");
        when(event.payload()).thenReturn(Map.of("eventId", "event-1", "alertId", 42, "service", "checkout"));
        when(outboxEventRepository.claimUnpublished(100)).thenReturn(List.of(event));
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
            .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("Kafka unavailable")));

        outboxPublisher.publishPending();

        verify(event, never()).markPublished();
        verify(outboxEventRepository, never()).updateById(event);
    }

    @Test
    void does_not_send_an_already_published_event_again() throws Exception {
        OutboxEventEntity event = mock(OutboxEventEntity.class);
        when(event.service()).thenReturn("checkout");
        when(event.payload()).thenReturn(Map.of("eventId", "event-1", "alertId", 42, "service", "checkout"));
        when(outboxEventRepository.claimUnpublished(100)).thenReturn(List.of(event), List.of());
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
            .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        outboxPublisher.publishPending();
        outboxPublisher.publishPending();

        verify(kafkaTemplate, times(1)).send(anyString(), anyString(), anyString());
    }
}

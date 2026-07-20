package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.entity.AlertOccurrenceEntity;
import com.opspilot.alert.repository.AlertOccurrenceRepository;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.event.repository.OutboxEventRepository;
import com.opspilot.event.entity.OutboxEventEntity;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class AlertPersistenceServiceImplTest {

    private final AlertRepository alertRepository = mock(AlertRepository.class);
    private final AlertOccurrenceRepository occurrenceRepository = mock(AlertOccurrenceRepository.class);
    private final OutboxEventRepository outboxRepository = mock(OutboxEventRepository.class);
    private final AlertPersistenceServiceImpl persistenceService = new AlertPersistenceServiceImpl(
        alertRepository,
        occurrenceRepository,
        outboxRepository
    );

    @Test
    void saves_an_accepted_alert_and_its_outbox_event_together() {
        IncomingAlert alert = incomingAlert();
        given(alertRepository.insert(any(AlertEntity.class))).willAnswer(invocation -> {
            AlertEntity inserted = invocation.getArgument(0, AlertEntity.class);
            ReflectionTestUtils.setField(inserted, "id", 42L);
            return 1;
        });

        assertThat(persistenceService.saveAccepted(AlertFingerprint.from(alert), alert).alertId())
            .isEqualTo(42L);

        verify(alertRepository).insert(any(AlertEntity.class));
        verify(outboxRepository).insert(any(OutboxEventEntity.class));
        verifyNoInteractions(occurrenceRepository);
    }

    @Test
    void records_an_occurrence_when_the_duplicate_alert_exists() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        AlertEntity existingAlert = mock(AlertEntity.class);
        given(alertRepository.selectByFingerprint(fingerprint.value())).willReturn(Optional.of(existingAlert));
        given(existingAlert.id()).willReturn(42L);

        assertThat(persistenceService.recordDuplicateOrRecover(fingerprint, alert).alertId()).isEqualTo(42L);

        verify(existingAlert).recordDuplicate();
        verify(alertRepository).updateById(existingAlert);
        verify(occurrenceRepository).insert(any(AlertOccurrenceEntity.class));
        verifyNoInteractions(outboxRepository);
    }

    @Test
    void recreates_the_alert_and_outbox_when_redis_says_duplicate_but_the_database_is_empty() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertRepository.selectByFingerprint(fingerprint.value())).willReturn(Optional.empty());
        given(alertRepository.insert(any(AlertEntity.class))).willAnswer(invocation -> {
            AlertEntity inserted = invocation.getArgument(0, AlertEntity.class);
            ReflectionTestUtils.setField(inserted, "id", 42L);
            return 1;
        });

        assertThat(persistenceService.recordDuplicateOrRecover(fingerprint, alert).alertId()).isEqualTo(42L);

        verify(alertRepository).insert(any(AlertEntity.class));
        verify(outboxRepository).insert(any(OutboxEventEntity.class));
        verifyNoInteractions(occurrenceRepository);
    }

    private IncomingAlert incomingAlert() {
        return IncomingAlert.sample("checkout", "prod", "HighLatency", Map.of("zone", "cn-a"));
    }
}

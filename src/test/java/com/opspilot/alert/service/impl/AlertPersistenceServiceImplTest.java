package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.repository.AlertOccurrenceRepository;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.event.repository.OutboxEventRepository;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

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
        AlertEntity savedAlert = mock(AlertEntity.class);
        given(alertRepository.save(any(AlertEntity.class))).willReturn(savedAlert);
        given(savedAlert.id()).willReturn(42L);

        assertThat(persistenceService.saveAccepted(AlertFingerprint.from(alert), alert).alertId())
            .isEqualTo(42L);

        verify(alertRepository).save(any(AlertEntity.class));
        verify(outboxRepository).save(any());
        verifyNoInteractions(occurrenceRepository);
    }

    @Test
    void records_an_occurrence_when_the_duplicate_alert_exists() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        AlertEntity existingAlert = mock(AlertEntity.class);
        given(alertRepository.findByFingerprint(fingerprint.value())).willReturn(Optional.of(existingAlert));
        given(existingAlert.id()).willReturn(42L);

        assertThat(persistenceService.recordDuplicateOrRecover(fingerprint, alert).alertId()).isEqualTo(42L);

        verify(existingAlert).recordDuplicate();
        verify(occurrenceRepository).save(any());
        verifyNoInteractions(outboxRepository);
    }

    @Test
    void recreates_the_alert_and_outbox_when_redis_says_duplicate_but_the_database_is_empty() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        AlertEntity savedAlert = mock(AlertEntity.class);
        given(alertRepository.findByFingerprint(fingerprint.value())).willReturn(Optional.empty());
        given(alertRepository.save(any(AlertEntity.class))).willReturn(savedAlert);
        given(savedAlert.id()).willReturn(42L);

        assertThat(persistenceService.recordDuplicateOrRecover(fingerprint, alert).alertId()).isEqualTo(42L);

        verify(alertRepository).save(any(AlertEntity.class));
        verify(outboxRepository).save(any());
        verifyNoInteractions(occurrenceRepository);
    }

    private IncomingAlert incomingAlert() {
        return IncomingAlert.sample("checkout", "prod", "HighLatency", Map.of("zone", "cn-a"));
    }
}

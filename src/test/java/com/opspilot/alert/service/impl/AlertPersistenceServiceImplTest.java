package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.opspilot.alert.dto.AlertPersistenceResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.event.entity.OutboxEventEntity;
import com.opspilot.event.repository.OutboxEventRepository;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AlertPersistenceServiceImplTest {

    private final AlertRepository alertRepository = mock(AlertRepository.class);
    private final OutboxEventRepository outboxRepository = mock(OutboxEventRepository.class);
    private final AlertPersistenceServiceImpl persistenceService = new AlertPersistenceServiceImpl(
        alertRepository,
        outboxRepository
    );

    @Test
    void save_or_find_inserts_alert_and_first_outbox_when_insert_returns_id() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertRepository.insertIgnoreConflictReturningId(any(AlertEntity.class))).willReturn(42L);

        AlertPersistenceResult result = persistenceService.saveOrFind(fingerprint, alert);

        assertThat(result).isEqualTo(AlertPersistenceResult.created(42L));
        verify(alertRepository).insertIgnoreConflictReturningId(any(AlertEntity.class));
        ArgumentCaptor<OutboxEventEntity> outboxCaptor = ArgumentCaptor.forClass(OutboxEventEntity.class);
        verify(outboxRepository).insert(outboxCaptor.capture());
        assertThat(outboxCaptor.getValue().service()).isEqualTo("checkout");
        assertThat(outboxCaptor.getValue().payload()).containsEntry("alertId", 42L);
    }

    @Test
    void save_or_find_queries_existing_id_without_writing_outbox_on_fingerprint_conflict() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertRepository.insertIgnoreConflictReturningId(any(AlertEntity.class))).willReturn(null);
        given(alertRepository.selectIdByFingerprint(fingerprint.value())).willReturn(42L);

        AlertPersistenceResult result = persistenceService.saveOrFind(fingerprint, alert);

        assertThat(result).isEqualTo(AlertPersistenceResult.existing(42L));
        verify(alertRepository).insertIgnoreConflictReturningId(any(AlertEntity.class));
        verify(alertRepository).selectIdByFingerprint(fingerprint.value());
        verifyNoInteractions(outboxRepository);
    }

    @Test
    void save_or_find_fails_explicitly_when_conflict_occurs_but_existing_id_cannot_be_found() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertRepository.insertIgnoreConflictReturningId(any(AlertEntity.class))).willReturn(null);
        given(alertRepository.selectIdByFingerprint(fingerprint.value())).willReturn(null);

        assertThatThrownBy(() -> persistenceService.saveOrFind(fingerprint, alert))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(fingerprint.value());

        verifyNoInteractions(outboxRepository);
    }

    @Test
    void save_or_find_propagates_outbox_failure_so_transaction_can_roll_back() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertRepository.insertIgnoreConflictReturningId(any(AlertEntity.class))).willReturn(42L);
        given(outboxRepository.insert(any(OutboxEventEntity.class)))
            .willThrow(new IllegalStateException("outbox insert failed"));

        assertThatThrownBy(() -> persistenceService.saveOrFind(fingerprint, alert))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("outbox insert failed");

        verify(alertRepository).insertIgnoreConflictReturningId(any(AlertEntity.class));
        verify(outboxRepository).insert(any(OutboxEventEntity.class));
    }

    private IncomingAlert incomingAlert() {
        return IncomingAlert.sample("checkout", "prod", "HighLatency", Map.of("zone", "cn-a"));
    }
}

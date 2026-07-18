package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.exception.AlertRateLimitedException;
import com.opspilot.alert.repository.AlertOccurrenceRepository;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.event.repository.OutboxEventRepository;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.support.AlertFingerprint;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AlertIngestionServiceImplTest {

    @Mock
    private AlertSuppressionService alertSuppressionService;

    @Mock
    private AlertRepository alertRepository;

    @Mock
    private AlertOccurrenceRepository alertOccurrenceRepository;

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @InjectMocks
    private AlertIngestionServiceImpl alertIngestionService;

    @Test
    void saves_a_new_alert_when_redis_accepts_the_fingerprint() {
        IncomingAlert alert = incomingAlert();
        AlertEntity savedAlert = mock(AlertEntity.class);
        given(alertSuppressionService.suppress(AlertFingerprint.from(alert)))
            .willReturn(new AlertSuppressionResult(AlertDecision.ACCEPTED, 1, 300));
        given(alertRepository.save(any(AlertEntity.class))).willReturn(savedAlert);
        given(savedAlert.id()).willReturn(42L);

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verify(alertRepository).save(any(AlertEntity.class));
        verify(outboxEventRepository).save(any());
        verifyNoInteractions(alertOccurrenceRepository);
    }

    @Test
    void records_only_an_occurrence_when_redis_marks_the_alert_as_a_duplicate() {
        IncomingAlert alert = incomingAlert();
        AlertEntity existingAlert = mock(AlertEntity.class);
        given(alertSuppressionService.suppress(AlertFingerprint.from(alert)))
            .willReturn(new AlertSuppressionResult(AlertDecision.DUPLICATE, 2, 299));
        given(alertRepository.findByFingerprint(AlertFingerprint.from(alert).value()))
            .willReturn(Optional.of(existingAlert));
        given(existingAlert.id()).willReturn(42L);

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verify(existingAlert).recordDuplicate();
        verify(alertOccurrenceRepository).save(any());
    }

    @Test
    void does_not_touch_the_database_when_redis_rate_limits_the_request() {
        IncomingAlert alert = incomingAlert();
        given(alertSuppressionService.suppress(AlertFingerprint.from(alert)))
            .willReturn(new AlertSuppressionResult(AlertDecision.RATE_LIMITED, 3, 1));

        assertThatThrownBy(() -> alertIngestionService.ingest(alert))
            .isInstanceOf(AlertRateLimitedException.class);

        verifyNoInteractions(alertRepository, alertOccurrenceRepository);
    }

    private IncomingAlert incomingAlert() {
        return IncomingAlert.sample("checkout", "prod", "HighLatency", Map.of("zone", "cn-a"));
    }
}

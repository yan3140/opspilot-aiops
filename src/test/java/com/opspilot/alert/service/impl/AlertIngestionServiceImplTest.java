package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertIngestionResult;
import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.exception.AlertRateLimitedException;
import com.opspilot.alert.service.AlertPersistenceService;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.alert.support.TransientDatabaseRetryExecutor;
import com.opspilot.observability.support.OpsPilotMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.TransientDataAccessResourceException;

@ExtendWith(MockitoExtension.class)
class AlertIngestionServiceImplTest {

    @Mock
    private AlertSuppressionService alertSuppressionService;

    @Mock
    private AlertPersistenceService alertPersistenceService;

    private AlertIngestionServiceImpl alertIngestionService;

    @BeforeEach
    void setUp() {
        alertIngestionService = new AlertIngestionServiceImpl(
            alertSuppressionService,
            alertPersistenceService,
            new TransientDatabaseRetryExecutor(),
            new OpsPilotMetrics(new SimpleMeterRegistry())
        );
    }

    @Test
    void persists_a_new_alert_when_redis_accepts_the_fingerprint() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(new AlertSuppressionResult(AlertDecision.ACCEPTED, 1, 300));
        given(alertPersistenceService.saveAccepted(fingerprint, alert))
            .willReturn(AlertIngestionResult.accepted(42L));

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verify(alertPersistenceService).saveAccepted(fingerprint, alert);
    }

    @Test
    void delegates_duplicate_recovery_to_the_transactional_persistence_service() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(new AlertSuppressionResult(AlertDecision.DUPLICATE, 2, 299));
        given(alertPersistenceService.recordDuplicateOrRecover(fingerprint, alert))
            .willReturn(AlertIngestionResult.accepted(42L));

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verify(alertPersistenceService).recordDuplicateOrRecover(fingerprint, alert);
    }

    @Test
    void retries_only_the_database_work_without_running_redis_again() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(new AlertSuppressionResult(AlertDecision.ACCEPTED, 1, 300));
        given(alertPersistenceService.saveAccepted(fingerprint, alert))
            .willThrow(new TransientDataAccessResourceException("database unavailable"))
            .willThrow(new TransientDataAccessResourceException("database unavailable"))
            .willReturn(AlertIngestionResult.accepted(42L));

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verify(alertSuppressionService, times(1)).suppress(fingerprint);
        verify(alertPersistenceService, times(3)).saveAccepted(fingerprint, alert);
    }

    @Test
    void does_not_retry_a_non_transient_database_or_programming_error() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(new AlertSuppressionResult(AlertDecision.ACCEPTED, 1, 300));
        given(alertPersistenceService.saveAccepted(fingerprint, alert))
            .willThrow(new IllegalStateException("invalid persistence state"));

        assertThatThrownBy(() -> alertIngestionService.ingest(alert))
            .isInstanceOf(IllegalStateException.class);

        verify(alertPersistenceService, times(1)).saveAccepted(fingerprint, alert);
    }

    @Test
    void does_not_touch_the_database_when_redis_rate_limits_the_request() {
        IncomingAlert alert = incomingAlert();
        given(alertSuppressionService.suppress(AlertFingerprint.from(alert)))
            .willReturn(new AlertSuppressionResult(AlertDecision.RATE_LIMITED, 3, 1));

        assertThatThrownBy(() -> alertIngestionService.ingest(alert))
            .isInstanceOf(AlertRateLimitedException.class);

        verifyNoInteractions(alertPersistenceService);
    }

    private IncomingAlert incomingAlert() {
        return IncomingAlert.sample("checkout", "prod", "HighLatency", Map.of("zone", "cn-a"));
    }
}

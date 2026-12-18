package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertPersistenceResult;
import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.exception.AlertIngestionPendingException;
import com.opspilot.alert.exception.AlertRateLimitedException;
import com.opspilot.alert.service.AlertPersistenceService;
import com.opspilot.alert.service.AlertStatsBufferService;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.alert.support.TransientDatabaseRetryExecutor;
import com.opspilot.observability.support.OpsPilotMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.TransientDataAccessResourceException;

@ExtendWith(MockitoExtension.class)
class AlertIngestionServiceImplTest {

    @Mock
    private AlertSuppressionService alertSuppressionService;

    @Mock
    private AlertPersistenceService alertPersistenceService;

    @Mock
    private AlertStatsBufferService alertStatsBufferService;

    private SimpleMeterRegistry meterRegistry;
    private AlertIngestionServiceImpl alertIngestionService;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        alertIngestionService = new AlertIngestionServiceImpl(
            alertSuppressionService,
            alertPersistenceService,
            alertStatsBufferService,
            new TransientDatabaseRetryExecutor(),
            new OpsPilotMetrics(meterRegistry)
        );
    }

    @Test
    void persists_alert_then_confirms_redis_after_transaction_commits() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.accepted(1, 15_000, "token-1"));
        given(alertPersistenceService.saveOrFind(fingerprint, alert))
            .willReturn(AlertPersistenceResult.created(42L));
        given(alertSuppressionService.confirm(fingerprint, "token-1", 42L)).willReturn(true);

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        InOrder order = inOrder(alertSuppressionService, alertPersistenceService);
        order.verify(alertSuppressionService).suppress(fingerprint);
        order.verify(alertPersistenceService).saveOrFind(fingerprint, alert);
        order.verify(alertSuppressionService).confirm(fingerprint, "token-1", 42L);
        verify(alertSuppressionService, never()).rollback(any(), any());
    }

    @Test
    void returns_confirmed_duplicate_alert_id_directly_without_touching_database() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.confirmedDuplicate(5, 240_000, 42L));

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verifyNoInteractions(alertPersistenceService);
        verify(alertSuppressionService, never()).confirm(any(), any(), any());
        verify(alertSuppressionService, never()).rollback(any(), any());
        assertThat(meterRegistry.find("opspilot_alerts_suppressed").tag("decision", "DUPLICATE").counter().count())
            .isEqualTo(1.0);
    }

    @Test
    void rejects_with_pending_exception_without_touching_database_when_another_request_holds_lease() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.pending(1, 12_000));

        assertThatThrownBy(() -> alertIngestionService.ingest(alert))
            .isInstanceOf(AlertIngestionPendingException.class);

        verifyNoInteractions(alertPersistenceService);
        verify(alertSuppressionService, never()).confirm(any(), any(), any());
        verify(alertSuppressionService, never()).rollback(any(), any());
        assertThat(meterRegistry.find("opspilot_alerts_suppressed").tag("decision", "PENDING").counter().count())
            .isEqualTo(1.0);
    }

    @Test
    void does_not_touch_the_database_when_redis_rate_limits_the_request() {
        IncomingAlert alert = incomingAlert();
        given(alertSuppressionService.suppress(AlertFingerprint.from(alert)))
            .willReturn(AlertSuppressionResult.rateLimited(1001, 1000));

        assertThatThrownBy(() -> alertIngestionService.ingest(alert))
            .isInstanceOf(AlertRateLimitedException.class);

        verifyNoInteractions(alertPersistenceService);
        verify(alertSuppressionService, never()).confirm(any(), any(), any());
        verify(alertSuppressionService, never()).rollback(any(), any());
        assertThat(meterRegistry.find("opspilot_alerts_suppressed").tag("decision", "RATE_LIMITED").counter().count())
            .isEqualTo(1.0);
    }

    @Test
    void retries_only_the_database_work_and_confirms_once_after_transient_recovery() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.accepted(1, 15_000, "token-retry"));
        given(alertPersistenceService.saveOrFind(fingerprint, alert))
            .willThrow(new TransientDataAccessResourceException("database unavailable"))
            .willThrow(new TransientDataAccessResourceException("database unavailable"))
            .willReturn(AlertPersistenceResult.created(42L));
        given(alertSuppressionService.confirm(fingerprint, "token-retry", 42L)).willReturn(true);

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verify(alertSuppressionService, times(1)).suppress(fingerprint);
        verify(alertPersistenceService, times(3)).saveOrFind(fingerprint, alert);
        verify(alertSuppressionService, times(1)).confirm(fingerprint, "token-retry", 42L);
        verify(alertSuppressionService, never()).rollback(any(), any());
    }

    @Test
    void rolls_back_pending_lease_when_transient_database_retries_are_exhausted() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.accepted(1, 15_000, "token-exhausted"));
        given(alertPersistenceService.saveOrFind(fingerprint, alert))
            .willThrow(new TransientDataAccessResourceException("db down"));
        given(alertSuppressionService.rollback(fingerprint, "token-exhausted")).willReturn(true);

        assertThatThrownBy(() -> alertIngestionService.ingest(alert))
            .isInstanceOf(TransientDataAccessResourceException.class)
            .hasMessageContaining("db down");

        verify(alertPersistenceService, times(3)).saveOrFind(fingerprint, alert);
        verify(alertSuppressionService, times(1)).rollback(fingerprint, "token-exhausted");
        verify(alertSuppressionService, never()).confirm(any(), any(), any());
    }

    @Test
    void does_not_retry_a_non_transient_database_error_and_rolls_back_pending_lease() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.accepted(1, 15_000, "token-err"));
        given(alertPersistenceService.saveOrFind(fingerprint, alert))
            .willThrow(new IllegalStateException("invalid persistence state"));

        assertThatThrownBy(() -> alertIngestionService.ingest(alert))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("invalid persistence state");

        verify(alertPersistenceService, times(1)).saveOrFind(fingerprint, alert);
        verify(alertSuppressionService, times(1)).rollback(fingerprint, "token-err");
        verify(alertSuppressionService, never()).confirm(any(), any(), any());
    }

    @Test
    void preserves_original_database_exception_even_when_redis_rollback_fails() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.accepted(1, 15_000, "token-rb-fail"));
        given(alertPersistenceService.saveOrFind(fingerprint, alert))
            .willThrow(new IllegalStateException("primary db failure"));
        RuntimeException rollbackError = new RuntimeException("redis rollback timeout");
        doThrow(rollbackError)
            .when(alertSuppressionService).rollback(fingerprint, "token-rb-fail");

        assertThatThrownBy(() -> alertIngestionService.ingest(alert))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("primary db failure")
            .hasSuppressedException(rollbackError);
    }

    @Test
    void still_returns_committed_alert_id_and_records_metric_when_redis_confirm_throws() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.accepted(1, 15_000, "token-backfill-err"));
        given(alertPersistenceService.saveOrFind(fingerprint, alert))
            .willReturn(AlertPersistenceResult.created(42L));
        doThrow(new RuntimeException("redis confirm timeout"))
            .when(alertSuppressionService).confirm(fingerprint, "token-backfill-err", 42L);

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verify(alertSuppressionService, never()).rollback(any(), any());
        assertThat(meterRegistry.find("opspilot_alerts_backfill_failures")
            .tag("service", "checkout")
            .counter()
            .count()).isEqualTo(1.0);
    }

    @Test
    void still_returns_committed_alert_id_when_confirm_returns_false_after_lease_expired() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.accepted(1, 15_000, "token-expired"));
        given(alertPersistenceService.saveOrFind(fingerprint, alert))
            .willReturn(AlertPersistenceResult.existing(42L));
        given(alertSuppressionService.confirm(fingerprint, "token-expired", 42L)).willReturn(false);

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verify(alertSuppressionService, never()).rollback(any(), any());
        verify(alertStatsBufferService, times(1)).recordDuplicate(42L);
    }

    @Test
    void does_not_record_duplicate_stat_for_brand_new_created_alert() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.accepted(1, 15_000, "token-new"));
        given(alertPersistenceService.saveOrFind(fingerprint, alert))
            .willReturn(AlertPersistenceResult.created(42L));
        given(alertSuppressionService.confirm(fingerprint, "token-new", 42L)).willReturn(true);

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verifyNoInteractions(alertStatsBufferService);
    }

    @Test
    void records_duplicate_stat_on_cache_rebuild_and_ignores_stats_redis_error_for_202() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.accepted(1, 15_000, "token-rebuild"));
        given(alertPersistenceService.saveOrFind(fingerprint, alert))
            .willReturn(AlertPersistenceResult.existing(42L));
        given(alertSuppressionService.confirm(fingerprint, "token-rebuild", 42L)).willReturn(true);
        doThrow(new RuntimeException("redis stats down"))
            .when(alertStatsBufferService).recordDuplicate(42L);

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verify(alertStatsBufferService).recordDuplicate(42L);
        verify(alertSuppressionService).confirm(fingerprint, "token-rebuild", 42L);
        assertThat(meterRegistry.find("opspilot_alert_stats_record_failures")
            .tag("service", "checkout")
            .counter()
            .count()).isEqualTo(1.0);
    }

    @Test
    void records_metric_and_still_returns_202_when_confirmed_hit_failed_to_record_stats() {
        IncomingAlert alert = incomingAlert();
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        given(alertSuppressionService.suppress(fingerprint))
            .willReturn(AlertSuppressionResult.confirmedDuplicate(3, 180_000, 42L, false));

        assertThat(alertIngestionService.ingest(alert).alertId()).isEqualTo(42L);

        verifyNoInteractions(alertPersistenceService, alertStatsBufferService);
        assertThat(meterRegistry.find("opspilot_alert_stats_record_failures")
            .tag("service", "checkout")
            .counter()
            .count()).isEqualTo(1.0);
    }

    private IncomingAlert incomingAlert() {
        return IncomingAlert.sample("checkout", "prod", "HighLatency", Map.of("zone", "cn-a"));
    }
}

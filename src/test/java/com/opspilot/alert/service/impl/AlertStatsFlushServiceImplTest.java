package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.opspilot.alert.config.AlertStatsFlushProperties;
import com.opspilot.alert.dto.AlertStatDelta;
import com.opspilot.alert.dto.AlertStatsFlushResult;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.service.AlertStatsBufferService;
import com.opspilot.observability.support.OpsPilotMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;

@ExtendWith(MockitoExtension.class)
class AlertStatsFlushServiceImplTest {

    private static final Instant NOW = Instant.parse("2026-12-02T12:00:30Z");

    @Mock
    private AlertStatsBufferService statsBufferService;

    @Mock
    private AlertRepository alertRepository;

    private SimpleMeterRegistry meterRegistry;
    private OpsPilotMetrics metrics;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        metrics = new OpsPilotMetrics(meterRegistry);
    }

    @Test
    void idle_flush_touches_zero_database_and_updates_pending_gauge_to_zero() {
        AlertStatsFlushServiceImpl service = createService(true, 2, 5);
        given(statsBufferService.drainBatch(2)).willReturn(List.of());
        given(statsBufferService.pendingCount()).willReturn(0L);

        AlertStatsFlushResult result = service.flushPending();

        assertThat(result).isEqualTo(new AlertStatsFlushResult(0, 0, 0L, false));
        verifyNoInteractions(alertRepository);
        assertThat(meterRegistry.find("opspilot_alert_stats_pending").gauge().value()).isZero();
    }

    @Test
    void flushes_multiple_batches_sorted_by_alert_id_and_records_metrics_and_lag() {
        AlertStatsFlushServiceImpl service = createService(true, 2, 5);
        Instant older = NOW.minusSeconds(12);
        Instant newer = NOW.minusSeconds(3);
        given(statsBufferService.drainBatch(2))
            .willReturn(List.of(new AlertStatDelta(30L, 4L, newer), new AlertStatDelta(10L, 2L, older)))
            .willReturn(List.of(new AlertStatDelta(20L, 5L, newer)));
        given(alertRepository.batchIncrementOccurrenceStats(anyList())).willReturn(2, 1);
        given(statsBufferService.pendingCount()).willReturn(0L);

        AlertStatsFlushResult result = service.flushPending();

        assertThat(result).isEqualTo(new AlertStatsFlushResult(2, 3, 11L, false));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AlertStatDelta>> captor = ArgumentCaptor.forClass(List.class);
        verify(alertRepository, times(2)).batchIncrementOccurrenceStats(captor.capture());
        assertThat(captor.getAllValues().get(0))
            .extracting(AlertStatDelta::alertId)
            .containsExactly(10L, 30L);
        assertThat(captor.getAllValues().get(1))
            .extracting(AlertStatDelta::alertId)
            .containsExactly(20L);

        assertThat(meterRegistry.find("opspilot_alert_stats_flushed_alerts").counter().count()).isEqualTo(3.0);
        assertThat(meterRegistry.find("opspilot_alert_stats_flushed_increments").counter().count()).isEqualTo(11.0);
        assertThat(meterRegistry.find("opspilot_alert_stats_lag").timer().count()).isEqualTo(2L);
        assertThat(meterRegistry.find("opspilot_alert_stats_lag").timer().max(java.util.concurrent.TimeUnit.SECONDS))
            .isGreaterThanOrEqualTo(12.0);
    }

    @Test
    void stops_at_max_batches_per_run_and_reports_remaining_pending_backlog() {
        AlertStatsFlushServiceImpl service = createService(true, 2, 2);
        given(statsBufferService.drainBatch(2))
            .willReturn(List.of(new AlertStatDelta(1L, 1L, NOW), new AlertStatDelta(2L, 1L, NOW)))
            .willReturn(List.of(new AlertStatDelta(3L, 1L, NOW), new AlertStatDelta(4L, 1L, NOW)));
        given(alertRepository.batchIncrementOccurrenceStats(anyList())).willReturn(2);
        given(statsBufferService.pendingCount()).willReturn(7L);

        AlertStatsFlushResult result = service.flushPending();

        assertThat(result).isEqualTo(new AlertStatsFlushResult(2, 4, 4L, false));
        verify(statsBufferService, times(2)).drainBatch(2);
        assertThat(meterRegistry.find("opspilot_alert_stats_pending").gauge().value()).isEqualTo(7.0);
    }

    @Test
    void records_persist_failure_accepts_undercount_without_requeueing_and_stops_current_tick() {
        AlertStatsFlushServiceImpl service = createService(true, 2, 5);
        given(statsBufferService.drainBatch(2))
            .willReturn(List.of(new AlertStatDelta(10L, 5L, NOW.minusSeconds(5)), new AlertStatDelta(20L, 3L, NOW)));
        given(alertRepository.batchIncrementOccurrenceStats(anyList()))
            .willThrow(new DataAccessResourceFailureException("postgres down"));
        given(statsBufferService.pendingCount()).willReturn(4L);

        AlertStatsFlushResult result = service.flushPending();

        assertThat(result).isEqualTo(new AlertStatsFlushResult(0, 0, 0L, true));
        verify(statsBufferService, times(1)).drainBatch(2);
        verify(statsBufferService, never()).recordDuplicate(10L);
        verify(statsBufferService, never()).recordDuplicate(20L);
        assertThat(meterRegistry.find("opspilot_alert_stats_flush_failures")
            .tag("stage", "persist")
            .tag("exception", "DataAccessResourceFailureException")
            .counter()
            .count()).isEqualTo(1.0);
        assertThat(meterRegistry.find("opspilot_alert_stats_pending").gauge().value()).isEqualTo(4.0);
    }

    @Test
    void records_drain_failure_without_touching_database() {
        AlertStatsFlushServiceImpl service = createService(true, 2, 5);
        given(statsBufferService.drainBatch(2)).willThrow(new IllegalStateException("redis unreachable"));

        AlertStatsFlushResult result = service.flushPending();

        assertThat(result).isEqualTo(new AlertStatsFlushResult(0, 0, 0L, true));
        verifyNoInteractions(alertRepository);
        assertThat(meterRegistry.find("opspilot_alert_stats_flush_failures")
            .tag("stage", "drain")
            .tag("exception", "IllegalStateException")
            .counter()
            .count()).isEqualTo(1.0);
    }

    @Test
    void scheduled_flush_skips_when_disabled_and_runs_when_enabled() {
        AlertStatsFlushServiceImpl disabledService = createService(false, 10, 5);
        disabledService.scheduledFlush();
        verifyNoInteractions(statsBufferService, alertRepository);

        AlertStatsFlushServiceImpl enabledService = createService(true, 10, 5);
        given(statsBufferService.drainBatch(10)).willReturn(List.of());
        given(statsBufferService.pendingCount()).willReturn(0L);
        enabledService.scheduledFlush();
        verify(statsBufferService).drainBatch(10);
    }

    private AlertStatsFlushServiceImpl createService(boolean enabled, int batchSize, int maxBatchesPerRun) {
        AlertStatsFlushProperties properties = new AlertStatsFlushProperties(
            enabled,
            Duration.ofSeconds(15),
            batchSize,
            maxBatchesPerRun
        );
        return new AlertStatsFlushServiceImpl(
            statsBufferService,
            alertRepository,
            properties,
            metrics,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }
}

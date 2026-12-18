package com.opspilot.observability.support;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.diagnosis.dto.DiagnosisStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * OpsPilot 平台级指标门面。
 *
 * <p>业务代码只描述发生了什么，指标名称、标签和 Gauge 生命周期集中在这里，
 * 避免每个 serviceImpl 都直接拼 Micrometer meter 名称。</p>
 */
@Component
public class OpsPilotMetrics {

    private static final String UNKNOWN = "unknown";

    private final MeterRegistry registry;
    private final AtomicInteger modelInflight = new AtomicInteger(0);
    private final AtomicLong alertStatsPending = new AtomicLong(0);
    private final Map<String, AtomicLong> kafkaLagGauges = new ConcurrentHashMap<>();

    public OpsPilotMetrics(MeterRegistry registry) {
        this.registry = registry;
        registry.gauge("opspilot_model_inflight", modelInflight);
        registry.gauge("opspilot_alert_stats_pending", alertStatsPending);
        updateKafkaConsumerLag("alert.accepted.v1", "opspilot-diagnosis", 0);
    }

    public MeterRegistry registry() {
        return registry;
    }

    public void recordAlertReceived(IncomingAlert alert) {
        Counter.builder("opspilot_alerts_received")
            .description("Alerts accepted by the webhook before suppression is applied")
            .tag("service", tag(alert.service()))
            .tag("environment", tag(alert.environment()))
            .register(registry)
            .increment();
    }

    public void recordAlertSuppressed(AlertDecision decision, IncomingAlert alert) {
        Counter.builder("opspilot_alerts_suppressed")
            .description("Alerts suppressed by duplicate, pending, or rate-limit decisions")
            .tag("decision", decision.name())
            .tag("service", tag(alert.service()))
            .tag("environment", tag(alert.environment()))
            .register(registry)
            .increment();
    }

    public void recordAlertBackfillFailure(IncomingAlert alert) {
        Counter.builder("opspilot_alerts_backfill_failures")
            .description("Confirmed alerts committed in PostgreSQL that failed to backfill Redis state")
            .tag("service", tag(alert.service()))
            .tag("environment", tag(alert.environment()))
            .register(registry)
            .increment();
    }

    public void recordAlertStatsRecordFailure(IncomingAlert alert) {
        Counter.builder("opspilot_alert_stats_record_failures")
            .description("Failed best-effort duplicate stats updates in Redis")
            .tag("service", tag(alert.service()))
            .tag("environment", tag(alert.environment()))
            .register(registry)
            .increment();
    }

    public void updateAlertStatsPending(long pendingCount) {
        alertStatsPending.set(Math.max(0L, pendingCount));
    }

    public void recordAlertStatsFlushed(int alertCount, long totalDelta, Duration maxLag) {
        if (alertCount > 0) {
            Counter.builder("opspilot_alert_stats_flushed_alerts")
                .description("Alert rows updated by async stats flush batches")
                .register(registry)
                .increment(alertCount);
        }
        if (totalDelta > 0) {
            Counter.builder("opspilot_alert_stats_flushed_increments")
                .description("Duplicate alert increments flushed to PostgreSQL")
                .register(registry)
                .increment(totalDelta);
        }
        Duration safeLag = maxLag == null || maxLag.isNegative() ? Duration.ZERO : maxLag;
        Timer.builder("opspilot_alert_stats_lag")
            .description("Observed lag between duplicate alert arrival and PostgreSQL stats flush")
            .register(registry)
            .record(safeLag);
    }

    public void recordAlertStatsFlushFailure(String stage, Throwable error) {
        Counter.builder("opspilot_alert_stats_flush_failures")
            .description("Failed async alert stats flush attempts")
            .tag("stage", tag(stage))
            .tag("exception", error == null ? UNKNOWN : error.getClass().getSimpleName())
            .register(registry)
            .increment();
    }

    public <T> T recordDiagnosis(DiagnosisStatus status, Supplier<T> work) {
        return recordDiagnosis(() -> status, work);
    }

    public <T> T recordDiagnosis(Supplier<DiagnosisStatus> statusSupplier, Supplier<T> work) {
        long started = System.nanoTime();
        try {
            return work.get();
        } finally {
            DiagnosisStatus status = statusSupplier.get();
            Timer.builder("opspilot_diagnosis_duration")
                .description("Diagnosis orchestration duration")
                .tag("status", status == null ? UNKNOWN : status.name())
                .publishPercentileHistogram()
                .register(registry)
                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        }
    }

    public <T> T recordModelCall(Supplier<T> call) {
        modelInflight.incrementAndGet();
        try {
            return call.get();
        } catch (RuntimeException exception) {
            Counter.builder("opspilot_model_failures")
                .description("Failed model calls")
                .tag("exception", exception.getClass().getSimpleName())
                .register(registry)
                .increment();
            throw exception;
        } finally {
            modelInflight.decrementAndGet();
        }
    }

    public void updateKafkaConsumerLag(String topic, String group, long lag) {
        String key = topic + "|" + group;
        kafkaLagGauges.computeIfAbsent(key, ignored -> {
            AtomicLong value = new AtomicLong(0);
            registry.gauge(
                "opspilot_kafka_consumer_lag",
                List.of(Tag.of("topic", tag(topic)), Tag.of("group", tag(group))),
                value
            );
            return value;
        }).set(Math.max(0, lag));
    }

    private static String tag(String value) {
        return value == null || value.isBlank() ? UNKNOWN : value;
    }
}

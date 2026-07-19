package com.opspilot.progress.entity;

import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** 持久化的诊断进度；Task 10 将基于序号提供 SSE 断线续传。 */
@Entity
@Table(name = "progress_event")
public class ProgressEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "diagnosis_task_id", nullable = false)
    private Long diagnosisTaskId;

    @Column(name = "sequence_number", nullable = false)
    private Long sequenceNumber;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> payload;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ProgressEventEntity() {
    }

    public static ProgressEventEntity diagnosisCreated(DiagnosisTaskEntity task) {
        var event = new ProgressEventEntity();
        event.diagnosisTaskId = task.id();
        event.sequenceNumber = 1L;
        event.eventType = "DIAGNOSIS_CREATED";
        event.payload = Map.of("status", task.status().name(), "alertId", task.alertId());
        event.createdAt = Instant.now();
        return event;
    }
}

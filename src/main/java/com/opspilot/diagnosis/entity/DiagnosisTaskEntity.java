package com.opspilot.diagnosis.entity;

import com.opspilot.diagnosis.dto.DiagnosisStatus;
import com.opspilot.diagnosis.support.DiagnosisStateMachine;
import com.opspilot.event.dto.AlertAcceptedEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** 由一条告警事件创建的诊断任务；sourceEventId 是 Kafka 重投时的幂等键。 */
@Entity
@Table(name = "diagnosis_task")
public class DiagnosisTaskEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "alert_id", nullable = false, unique = true)
    private Long alertId;

    @Column(name = "source_event_id", nullable = false, unique = true)
    private UUID sourceEventId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private DiagnosisStatus status;

    @Column(name = "failure_reason")
    private String failureReason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected DiagnosisTaskEntity() {
    }

    public static DiagnosisTaskEntity pending(AlertAcceptedEvent event) {
        var task = new DiagnosisTaskEntity();
        task.alertId = event.alertId();
        task.sourceEventId = event.eventId();
        task.status = DiagnosisStatus.PENDING;
        task.createdAt = Instant.now();
        task.updatedAt = task.createdAt;
        return task;
    }

    public Long id() {
        return id;
    }

    public Long alertId() {
        return alertId;
    }

    public UUID sourceEventId() {
        return sourceEventId;
    }

    public DiagnosisStatus status() {
        return status;
    }

    /** 状态变化必须经过状态机；终态同时固化完成时间和失败/降级原因。 */
    public void transitionTo(
        DiagnosisStatus target,
        DiagnosisStateMachine stateMachine,
        String terminalReason
    ) {
        DiagnosisStatus next = stateMachine.transition(status, target);
        Instant now = Instant.now();
        if (startedAt == null) {
            startedAt = now;
        }
        status = next;
        updatedAt = now;
        if (isTerminal(next)) {
            completedAt = now;
            if (next == DiagnosisStatus.DEGRADED || next == DiagnosisStatus.FAILED) {
                failureReason = terminalReason;
            }
        }
    }

    public String failureReason() {
        return failureReason;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public Instant completedAt() {
        return completedAt;
    }

    private boolean isTerminal(DiagnosisStatus candidate) {
        return candidate == DiagnosisStatus.SUCCEEDED
            || candidate == DiagnosisStatus.DEGRADED
            || candidate == DiagnosisStatus.FAILED;
    }
}

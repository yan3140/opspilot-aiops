package com.opspilot.diagnosis.entity;

import com.opspilot.diagnosis.dto.DiagnosisStatus;
import com.opspilot.diagnosis.support.DiagnosisStateMachine;
import com.opspilot.event.dto.AlertAcceptedEvent;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.opspilot.shared.persistence.UuidTypeHandler;
import java.time.Instant;
import java.util.UUID;

/** 由一条告警事件创建的诊断任务；sourceEventId 是 Kafka 重投时的幂等键。 */
@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY)
@TableName(value = "diagnosis_task", autoResultMap = true)
public class DiagnosisTaskEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long alertId;

    @TableField(typeHandler = UuidTypeHandler.class)
    private UUID sourceEventId;

    private DiagnosisStatus status;

    private String failureReason;

    private Instant createdAt;

    private Instant startedAt;

    private Instant completedAt;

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

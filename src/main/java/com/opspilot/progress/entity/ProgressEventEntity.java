package com.opspilot.progress.entity;

import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.opspilot.shared.persistence.JsonbTypeHandler;
import java.time.Instant;
import java.util.Map;

/** 持久化的诊断进度；Task 10 将基于序号提供 SSE 断线续传。 */
@TableName(value = "progress_event", autoResultMap = true)
public class ProgressEventEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long diagnosisTaskId;

    private Long sequenceNumber;

    private String eventType;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private Map<String, Object> payload;

    private Instant createdAt;

    protected ProgressEventEntity() {
    }

    public static ProgressEventEntity of(
        Long diagnosisTaskId,
        Long sequenceNumber,
        String eventType,
        Map<String, ?> payload
    ) {
        var event = new ProgressEventEntity();
        event.diagnosisTaskId = diagnosisTaskId;
        event.sequenceNumber = sequenceNumber;
        event.eventType = eventType;
        event.payload = Map.copyOf(payload);
        event.createdAt = Instant.now();
        return event;
    }

    public static ProgressEventEntity diagnosisCreated(DiagnosisTaskEntity task) {
        return of(task.id(), 1L, "DIAGNOSIS_CREATED", Map.of(
            "status", task.status().name(),
            "alertId", task.alertId(),
            "message", "诊断任务已创建"
        ));
    }

    public Long id() {
        return id;
    }

    public Long diagnosisTaskId() {
        return diagnosisTaskId;
    }

    public Long sequenceNumber() {
        return sequenceNumber;
    }

    public String eventType() {
        return eventType;
    }

    public Map<String, Object> payload() {
        return Map.copyOf(payload);
    }

    public Instant createdAt() {
        return createdAt;
    }
}

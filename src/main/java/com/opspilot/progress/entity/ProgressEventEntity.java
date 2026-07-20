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

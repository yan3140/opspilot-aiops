package com.opspilot.alert.entity;

import com.opspilot.alert.dto.IncomingAlert;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.opspilot.shared.persistence.JsonbTypeHandler;
import java.time.Instant;
import java.util.Map;

/** 单次告警观测记录；只保存外键 id，避免 ORM 隐式关联和懒加载。 */
@TableName(value = "alert_occurrence", autoResultMap = true)
public class AlertOccurrenceEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long alertId;

    private Instant observedAt;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private Map<String, String> payload;

    private Instant createdAt;

    protected AlertOccurrenceEntity() {
    }

    public AlertOccurrenceEntity(AlertEntity alert, IncomingAlert incomingAlert) {
        this.alertId = alert.id();
        this.observedAt = Instant.now();
        this.payload = Map.copyOf(incomingAlert.labels());
        this.createdAt = observedAt;
    }
}

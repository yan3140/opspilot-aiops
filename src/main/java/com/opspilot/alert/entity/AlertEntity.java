package com.opspilot.alert.entity;

import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.support.AlertFingerprint;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.opspilot.shared.persistence.JsonbTypeHandler;
import java.time.Instant;
import java.util.Map;

/** 告警聚合持久化对象；简单 CRUD 由 MyBatis-Plus 根据表映射生成。 */
@TableName(value = "alert", autoResultMap = true)
public class AlertEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String fingerprint;

    private String service;

    private String environment;

    private String ruleName;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private Map<String, String> labels;

    private long occurrenceCount;

    private Instant createdAt;

    private Instant lastSeenAt;

    protected AlertEntity() {
    }

    public AlertEntity(AlertFingerprint fingerprint, IncomingAlert alert) {
        this.fingerprint = fingerprint.value();
        this.service = alert.service();
        this.environment = alert.environment();
        this.ruleName = alert.rule();
        this.labels = Map.copyOf(alert.labels());
        this.createdAt = Instant.now();
        this.lastSeenAt = createdAt;
        this.occurrenceCount = 1;
    }

    public Long id() {
        return id;
    }

    public String fingerprint() {
        return fingerprint;
    }

    public void recordDuplicate() {
        occurrenceCount++;
        lastSeenAt = Instant.now();
    }
}

package com.opspilot.event.entity;

import com.opspilot.event.config.KafkaTopics;
import com.opspilot.event.dto.AlertAcceptedEvent;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.opspilot.shared.persistence.JsonbTypeHandler;
import com.opspilot.shared.persistence.UuidTypeHandler;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** 与业务数据同事务保存的待投递事件；payload 保留 service 以作为 Kafka 分区键。 */
@TableName(value = "outbox_event", autoResultMap = true)
public class OutboxEventEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField(typeHandler = UuidTypeHandler.class)
    private UUID eventId;

    private String aggregateType;

    private Long aggregateId;

    private String eventType;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private Map<String, Object> payload;

    private Instant createdAt;

    private Instant publishedAt;

    public Long id() {
        return id;
    }

    protected OutboxEventEntity() {
    }

    public static OutboxEventEntity alertAccepted(Long alertId, String service) {
        // eventId 是跨 Kafka 消费链路的幂等标识，不能使用数据库自增 id 替代。
        AlertAcceptedEvent payload = AlertAcceptedEvent.create(alertId, service);
        var event = new OutboxEventEntity();
        event.eventId = payload.eventId();
        event.aggregateType = "ALERT";
        event.aggregateId = alertId;
        event.eventType = KafkaTopics.ALERT_ACCEPTED;
        event.payload = payload.toPayload();
        event.createdAt = Instant.now();
        return event;
    }

    public UUID eventId() {
        return eventId;
    }

    public String service() {
        return payload.get("service").toString();
    }

    public Map<String, Object> payload() {
        return payload;
    }

    public Instant publishedAt() {
        return publishedAt;
    }

    public void markPublished() {
        publishedAt = Instant.now();
    }
}

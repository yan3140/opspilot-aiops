package com.opspilot.event.entity;

import com.opspilot.event.config.KafkaTopics;
import com.opspilot.event.dto.AlertAcceptedEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** 与业务数据同事务保存的待投递事件；payload 保留 service 以作为 Kafka 分区键。 */
@Entity
@Table(name = "outbox_event")
public class OutboxEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, unique = true)
    private UUID eventId;

    @Column(name = "aggregate_type", nullable = false)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false)
    private Long aggregateId;

    @Column(name = "event_type", nullable = false)
    private String eventType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> payload;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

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

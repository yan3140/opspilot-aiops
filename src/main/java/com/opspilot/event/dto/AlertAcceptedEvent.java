package com.opspilot.event.dto;

import java.util.Map;
import java.util.UUID;

/**
 * 告警首次被接受后发送到 Kafka 的稳定消息载荷。
 * eventId 用于下游幂等消费，service 同时作为 Kafka 分区键保证同服务事件有序。
 */
public record AlertAcceptedEvent(UUID eventId, Long alertId, String service) {

    public static AlertAcceptedEvent create(Long alertId, String service) {
        return new AlertAcceptedEvent(UUID.randomUUID(), alertId, service);
    }

    public Map<String, Object> toPayload() {
        return Map.of(
            "eventId", eventId.toString(),
            "alertId", alertId,
            "service", service
        );
    }
}

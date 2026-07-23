package com.opspilot.diagnosis.dto;

import java.time.Instant;
import java.util.Map;

/** 交给 Agent 的告警画像，只保留诊断必要字段，避免把原始 payload 整包塞进模型。 */
public record AlertProfile(
    Long alertId,
    String service,
    String environment,
    String ruleName,
    Map<String, String> labels,
    Instant windowStart,
    Instant windowEnd
) {

    public AlertProfile {
        labels = Map.copyOf(labels == null ? Map.of() : labels);
    }
}

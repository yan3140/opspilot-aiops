package com.opspilot.evidence.dto;

import java.time.Instant;
import java.util.Map;

/** 一条归一化的可追溯证据，供后续持久化和 AI 编排使用。 */
public record EvidenceItem(
    SourceType sourceType,
    String templateId,
    Instant observedAt,
    String content,
    Map<String, String> metadata
) {

    public EvidenceItem {
        metadata = Map.copyOf(metadata);
    }

    public enum SourceType {
        PROMETHEUS,
        LOKI
    }
}

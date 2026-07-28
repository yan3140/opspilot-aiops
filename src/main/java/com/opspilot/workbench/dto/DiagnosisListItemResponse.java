package com.opspilot.workbench.dto;

import com.opspilot.diagnosis.dto.DiagnosisStatus;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** 首页诊断队列行 DTO；字段只面向工作台展示，避免模板直接依赖数据库实体。 */
public record DiagnosisListItemResponse(
    Long diagnosisId,
    Long alertId,
    String service,
    String environment,
    String ruleName,
    String severity,
    DiagnosisStatus status,
    Long occurrenceCount,
    Instant createdAt,
    Instant lastSeenAt,
    String summary,
    Double confidence,
    String latestProgressMessage
) {
    private static final DateTimeFormatter COMPACT_TIME =
        DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"));

    public String displaySeverity() {
        return severity == null || severity.isBlank() ? "unknown" : severity;
    }

    public String displaySummary() {
        return summary == null || summary.isBlank() ? "AI 仍在分析，等待更多证据。" : summary;
    }

    public String displayProgress() {
        return latestProgressMessage == null || latestProgressMessage.isBlank()
            ? status.name()
            : latestProgressMessage;
    }

    public String displayLastSeenAt() {
        return lastSeenAt == null ? "N/A" : COMPACT_TIME.format(lastSeenAt);
    }
}

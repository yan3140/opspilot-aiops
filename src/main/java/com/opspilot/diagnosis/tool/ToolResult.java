package com.opspilot.diagnosis.tool;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import java.time.Instant;
import java.util.List;

/**
 * 工具调用结果。
 *
 * <p>工具失败不会伪装成空证据，而是以 FAILED 结果进入证据质量评估，
 * 这样最终报告能诚实说明“缺了什么”。</p>
 */
public record ToolResult(
    String toolName,
    Status status,
    List<EvidenceBundle.EvidenceRecord> evidence,
    Instant startedAt,
    Instant finishedAt,
    String errorMessage
) {

    public ToolResult {
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
    }

    public static ToolResult success(
        String toolName,
        List<EvidenceBundle.EvidenceRecord> evidence,
        Instant startedAt,
        Instant finishedAt
    ) {
        return new ToolResult(toolName, Status.SUCCEEDED, evidence, startedAt, finishedAt, null);
    }

    public static ToolResult failure(String toolName, Instant startedAt, Instant finishedAt, String errorMessage) {
        return new ToolResult(toolName, Status.FAILED, List.of(), startedAt, finishedAt, errorMessage);
    }

    public enum Status {
        SUCCEEDED,
        FAILED
    }
}

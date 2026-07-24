package com.opspilot.diagnosis.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 诊断详情页响应 DTO；只暴露用户可理解的告警、证据、进度和结论，不暴露 prompt、密钥或内部工具参数。 */
public record DiagnosisDetailResponse(
    Long diagnosisId,
    DiagnosisStatus status,
    String failureReason,
    AlertView alert,
    ResultView result,
    List<EvidenceView> evidence,
    List<ProgressView> progress
) {

    public DiagnosisDetailResponse {
        evidence = List.copyOf(evidence);
        progress = List.copyOf(progress);
    }

    public record AlertView(
        Long alertId,
        String service,
        String environment,
        String ruleName,
        Map<String, String> labels
    ) {
        public AlertView {
            labels = Map.copyOf(labels);
        }
    }

    public record ResultView(
        String summary,
        Double confidence,
        List<Map<String, Object>> rootCauses,
        List<String> evidenceIds,
        List<Map<String, Object>> actions,
        List<Map<String, Object>> citations
    ) {
        public ResultView {
            rootCauses = List.copyOf(rootCauses);
            evidenceIds = List.copyOf(evidenceIds);
            actions = List.copyOf(actions);
            citations = List.copyOf(citations);
        }
    }

    public record EvidenceView(
        Long sequenceNumber,
        String sourceType,
        String sourceReference,
        String content,
        Instant createdAt
    ) {
    }

    public record ProgressView(
        Long sequenceNumber,
        String eventType,
        Map<String, Object> payload,
        Instant createdAt
    ) {
        public ProgressView {
            payload = Map.copyOf(payload);
        }
    }
}

package com.opspilot.diagnosis.dto;

import java.util.List;

/** Agent 最终结构化报告：结论、证据引用、建议和降级原因必须分开表达。 */
public record AgentDiagnosisOutput(
    String summary,
    List<ScoredHypothesis> rootCauses,
    double confidence,
    List<RecommendedAction> recommendedActions,
    List<String> missingEvidence,
    boolean degraded,
    String degradationReason
) {

    public AgentDiagnosisOutput {
        rootCauses = List.copyOf(rootCauses);
        recommendedActions = List.copyOf(recommendedActions);
        missingEvidence = List.copyOf(missingEvidence);
        confidence = Math.max(0, Math.min(1, confidence));
    }

    public static AgentDiagnosisOutput degraded(String summary, String reason, List<String> missingEvidence) {
        return new AgentDiagnosisOutput(summary, List.of(), 0, List.of(), missingEvidence, true, reason);
    }
}

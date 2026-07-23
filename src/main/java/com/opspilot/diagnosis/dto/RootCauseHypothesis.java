package com.opspilot.diagnosis.dto;

import java.util.List;

/** 模型生成的候选根因，不直接作为最终结论，必须再经过程序评分和校验。 */
public record RootCauseHypothesis(
    String title,
    String reasoning,
    List<String> supportingEvidenceRefs,
    List<String> contradictingEvidenceRefs,
    List<String> missingEvidence,
    double initialConfidence
) {

    public RootCauseHypothesis {
        supportingEvidenceRefs = List.copyOf(supportingEvidenceRefs);
        contradictingEvidenceRefs = List.copyOf(contradictingEvidenceRefs);
        missingEvidence = List.copyOf(missingEvidence);
    }
}

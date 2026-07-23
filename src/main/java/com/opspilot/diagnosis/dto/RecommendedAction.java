package com.opspilot.diagnosis.dto;

import java.util.List;

/** 人工排查建议，不代表自动执行动作；所有建议都必须能追溯到候选根因和证据。 */
public record RecommendedAction(
    String title,
    String description,
    RiskLevel riskLevel,
    String hypothesisTitle,
    List<String> evidenceRefs
) {

    public RecommendedAction {
        evidenceRefs = List.copyOf(evidenceRefs);
    }

    public enum RiskLevel {
        LOW,
        MEDIUM,
        HIGH
    }
}

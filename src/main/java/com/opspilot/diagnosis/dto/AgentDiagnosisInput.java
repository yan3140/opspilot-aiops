package com.opspilot.diagnosis.dto;

import java.util.List;

/** 模型阶段的窄输入：画像、时间线和已抽取信号，不包含任意工具权限。 */
public record AgentDiagnosisInput(
    AlertProfile alertProfile,
    IncidentTimeline timeline,
    List<DiagnosticSignal> signals
) {

    public AgentDiagnosisInput {
        signals = List.copyOf(signals);
    }
}

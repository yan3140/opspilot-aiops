package com.opspilot.diagnosis.dto;

import java.util.List;

/** 从时间线抽出的最小诊断信号；每个信号必须绑定证据，不能空口生成。 */
public record DiagnosticSignal(
    String name,
    SignalType type,
    double strength,
    String description,
    List<String> evidenceRefs
) {

    public DiagnosticSignal {
        evidenceRefs = List.copyOf(evidenceRefs);
    }

    public enum SignalType {
        SUPPORTING,
        CONTRADICTING,
        MISSING
    }
}

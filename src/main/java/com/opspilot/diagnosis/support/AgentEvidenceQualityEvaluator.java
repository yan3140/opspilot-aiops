package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.ToolResult;
import org.springframework.stereotype.Component;

/** 根据证据来源覆盖度决定是否进入模型，证据不足时宁可降级也不让模型硬猜。 */
@Component
public class AgentEvidenceQualityEvaluator {

    public EvidenceQuality evaluate(EvidenceBundle bundle) {
        boolean alert = !bundle.bySource(EvidenceBundle.EvidenceSource.ALERT).isEmpty();
        boolean metrics = !bundle.bySource(EvidenceBundle.EvidenceSource.PROMETHEUS).isEmpty();
        boolean logs = !bundle.bySource(EvidenceBundle.EvidenceSource.LOKI).isEmpty();
        boolean knowledge = !bundle.bySource(EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE).isEmpty();
        boolean hasToolFailure = bundle.toolResults().stream().anyMatch(result -> result.status() == ToolResult.Status.FAILED);
        int usefulSources = (metrics ? 1 : 0) + (logs ? 1 : 0) + (knowledge ? 1 : 0);
        if (!alert || usefulSources == 0) {
            return EvidenceQuality.INSUFFICIENT;
        }
        if (usefulSources < 2 || hasToolFailure) {
            return EvidenceQuality.PARTIAL;
        }
        return EvidenceQuality.SUFFICIENT;
    }
}

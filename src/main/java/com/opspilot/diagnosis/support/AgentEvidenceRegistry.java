package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.AlertProfile;
import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.ToolResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 证据登记器负责生成稳定、短小、可引用的 evidenceId。
 *
 * <p>编号按来源分别递增，例如 alert:A1、metric:M1、log:L1、knowledge:K1。
 * 这样报告中引用的是稳定标识，而不是大段原始文本。</p>
 */
@Component
public class AgentEvidenceRegistry {

    private static final Map<EvidenceBundle.EvidenceSource, String> PREFIX = Map.of(
        EvidenceBundle.EvidenceSource.ALERT, "alert:A",
        EvidenceBundle.EvidenceSource.PROMETHEUS, "metric:M",
        EvidenceBundle.EvidenceSource.LOKI, "log:L",
        EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE, "knowledge:K",
        EvidenceBundle.EvidenceSource.TOOL_ERROR, "tool:T"
    );

    public EvidenceBundle register(AlertProfile profile, List<ToolResult> toolResults) {
        var counters = new LinkedHashMap<EvidenceBundle.EvidenceSource, Integer>();
        var evidence = new ArrayList<EvidenceBundle.EvidenceRecord>();
        evidence.add(assignId(new EvidenceBundle.EvidenceRecord(
            "",
            EvidenceBundle.EvidenceSource.ALERT,
            profile.windowEnd(),
            profile.ruleName(),
            "service=%s environment=%s rule=%s labels=%s".formatted(
                profile.service(), profile.environment(), profile.ruleName(), profile.labels()
            ),
            Map.of("service", profile.service(), "environment", profile.environment())
        ), counters));
        for (ToolResult result : toolResults) {
            if (result.status() == ToolResult.Status.FAILED) {
                evidence.add(assignId(new EvidenceBundle.EvidenceRecord(
                    "",
                    EvidenceBundle.EvidenceSource.TOOL_ERROR,
                    result.finishedAt(),
                    result.toolName(),
                    result.errorMessage(),
                    Map.of("toolName", result.toolName())
                ), counters));
                continue;
            }
            for (EvidenceBundle.EvidenceRecord record : result.evidence()) {
                evidence.add(assignId(record, counters));
            }
        }
        return new EvidenceBundle(profile, evidence, toolResults);
    }

    private EvidenceBundle.EvidenceRecord assignId(
        EvidenceBundle.EvidenceRecord record,
        Map<EvidenceBundle.EvidenceSource, Integer> counters
    ) {
        int next = counters.getOrDefault(record.source(), 0) + 1;
        counters.put(record.source(), next);
        return new EvidenceBundle.EvidenceRecord(
            PREFIX.get(record.source()) + next,
            record.source(),
            record.observedAt(),
            record.sourceReference(),
            record.content(),
            record.metadata()
        );
    }
}

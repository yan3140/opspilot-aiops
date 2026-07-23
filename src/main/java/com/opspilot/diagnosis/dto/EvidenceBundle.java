package com.opspilot.diagnosis.dto;

import com.opspilot.diagnosis.tool.ToolResult;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Agent 推理前的完整证据包。
 *
 * <p>模型只能引用这里登记过的 evidenceId。编号由程序生成而不是由模型生成，
 * 这是控制幻觉和保证“结论可追溯”的核心边界。</p>
 */
public record EvidenceBundle(
    AlertProfile alertProfile,
    List<EvidenceRecord> evidence,
    List<ToolResult> toolResults
) {

    public EvidenceBundle {
        evidence = List.copyOf(evidence);
        toolResults = List.copyOf(toolResults);
    }

    public Set<String> evidenceIds() {
        var ids = new LinkedHashSet<String>();
        evidence.forEach(record -> ids.add(record.evidenceId()));
        return Set.copyOf(ids);
    }

    public List<EvidenceRecord> bySource(EvidenceSource source) {
        return evidence.stream()
            .filter(record -> record.source() == source)
            .toList();
    }

    public record EvidenceRecord(
        String evidenceId,
        EvidenceSource source,
        Instant observedAt,
        String sourceReference,
        String content,
        Map<String, String> metadata
    ) {

        public EvidenceRecord {
            if (evidenceId == null) {
                evidenceId = "";
            }
            if (sourceReference == null || sourceReference.isBlank()) {
                sourceReference = source.name();
            }
            if (content == null) {
                content = "";
            }
            metadata = Map.copyOf(metadata == null ? Map.of() : metadata);
        }
    }

    public enum EvidenceSource {
        ALERT,
        PROMETHEUS,
        LOKI,
        KNOWLEDGE_BASE,
        TOOL_ERROR
    }
}

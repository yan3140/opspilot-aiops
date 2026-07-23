package com.opspilot.diagnosis.tool.impl;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.DiagnosisTool;
import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.ToolResult;
import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import java.time.Instant;
import java.util.Map;
import org.springframework.stereotype.Component;

/** RAG 知识检索工具，只把知识库引用转成可追踪证据，不让模型自行检索外部资料。 */
@Component
public class KnowledgeSearchTool implements DiagnosisTool {

    public static final String NAME = "knowledge.search";

    private final KnowledgeRetriever knowledgeRetriever;

    public KnowledgeSearchTool(KnowledgeRetriever knowledgeRetriever) {
        this.knowledgeRetriever = knowledgeRetriever;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public ToolResult execute(ToolInput input) {
        Instant startedAt = Instant.now();
        try {
            var profile = input.alertProfile();
            String query = profile.service() + " " + profile.ruleName() + " " + profile.environment();
            var evidence = knowledgeRetriever.search(query).stream()
                .map(this::toRecord)
                .toList();
            return ToolResult.success(name(), evidence, startedAt, Instant.now());
        } catch (RuntimeException exception) {
            return ToolResult.failure(name(), startedAt, Instant.now(), exception.getMessage());
        }
    }

    private EvidenceBundle.EvidenceRecord toRecord(KnowledgeCitation citation) {
        return new EvidenceBundle.EvidenceRecord(
            "",
            EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE,
            Instant.now(),
            citation.source() + "#" + citation.section() + ":" + citation.chunkIndex(),
            citation.content(),
            Map.of(
                "documentId", String.valueOf(citation.documentId()),
                "title", citation.title(),
                "similarity", String.valueOf(citation.similarity())
            )
        );
    }
}

package com.opspilot.diagnosis.tool.impl;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.DiagnosisTool;
import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.ToolResult;
import com.opspilot.knowledge.config.KnowledgeRetrievalProperties;
import com.opspilot.knowledge.core.domain.KnowledgeCitation;
import com.opspilot.knowledge.core.retrieval.ContextBudget;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import com.opspilot.knowledge.core.retrieval.RetrievalResult;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** RAG 知识检索工具，只把知识库引用转成可追踪证据，不让模型自行检索外部资料。 */
@Component
public class KnowledgeSearchTool implements DiagnosisTool {

    public static final String NAME = "knowledge.search";
    private static final String KNOWLEDGE_BASE_ID = "opspilot";

    private final KnowledgeRetriever knowledgeRetriever;
    private final KnowledgeRetrievalProperties retrievalProperties;

    @Autowired
    public KnowledgeSearchTool(
        KnowledgeRetriever knowledgeRetriever,
        KnowledgeRetrievalProperties retrievalProperties
    ) {
        this.knowledgeRetriever = knowledgeRetriever;
        this.retrievalProperties = retrievalProperties;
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
            RetrievalResult retrieval = knowledgeRetriever.retrieve(new RetrievalQuery(
                KNOWLEDGE_BASE_ID,
                query,
                Map.of(
                    "service", profile.service(),
                    "ruleName", profile.ruleName(),
                    "environment", profile.environment()
                ),
                Map.of(),
                RetrievalMode.AUTO,
                retrievalProperties.topK(),
                retrievalProperties.candidateK(),
                new ContextBudget(
                    retrievalProperties.maxInputTokens(),
                    retrievalProperties.reservedOutputTokens(),
                    retrievalProperties.safetyMarginTokens()
                ),
                "diagnosis-alert-" + profile.alertId()
            ));
            var evidence = retrieval.citations().stream()
                .map(citation -> toRecord(citation, retrieval))
                .toList();
            return ToolResult.success(name(), evidence, startedAt, Instant.now());
        } catch (RuntimeException exception) {
            return ToolResult.failure(name(), startedAt, Instant.now(), exception.getMessage());
        }
    }

    private EvidenceBundle.EvidenceRecord toRecord(KnowledgeCitation citation, RetrievalResult retrieval) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("documentId", citation.documentId());
        metadata.put("documentVersionId", citation.documentVersionId());
        metadata.put("title", citation.title());
        metadata.put("chunkId", citation.chunkId());
        metadata.put("requestedMode", retrieval.requestedMode().name());
        metadata.put("selectedMode", retrieval.selectedMode().name());
        metadata.put("degraded", String.valueOf(retrieval.degraded()));
        metadata.put("degradationReasons", retrieval.degradationReasons().stream()
            .map(Enum::name)
            .collect(java.util.stream.Collectors.joining(",")));
        metadata.put("totalElapsedMillis", String.valueOf(retrieval.totalElapsedMillis()));
        metadata.put("exactMatch", String.valueOf(citation.exactMatch()));
        putIfPresent(metadata, "exactType", citation.exactType());
        putIfPresent(metadata, "keywordRank", citation.keywordRank());
        putIfPresent(metadata, "vectorRank", citation.vectorRank());
        putIfPresent(metadata, "vectorSimilarity", citation.vectorSimilarity());
        putIfPresent(metadata, "keywordScore", citation.keywordScore());
        putIfPresent(metadata, "rrfScore", citation.rrfScore());
        putIfPresent(metadata, "finalScore", citation.finalScore());
        return new EvidenceBundle.EvidenceRecord(
            "",
            EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE,
            Instant.now(),
            citation.source() + "#" + citation.section() + ":" + chunkIndex(citation.chunkId()),
            citation.content(),
            metadata
        );
    }

    private void putIfPresent(Map<String, String> metadata, String key, Object value) {
        if (value != null) {
            metadata.put(key, value.toString());
        }
    }

    private int chunkIndex(String chunkId) {
        int separator = chunkId.lastIndexOf(':');
        if (separator < 0 || separator == chunkId.length() - 1) {
            return 0;
        }
        try {
            return Integer.parseInt(chunkId.substring(separator + 1));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}

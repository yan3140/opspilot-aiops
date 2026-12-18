package com.opspilot.knowledge.support;

import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.port.VectorRetriever;
import com.opspilot.knowledge.core.retrieval.RetrievalCandidate;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Spring AI / pgvector 到知识库公共内核 VectorRetriever 的 Adapter。
 * 向量库的 metadata 只作为候选来源，最终仍以 Scope 过滤，避免旧版本或未发布文档成为诊断证据。
 */
@Service
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
public class PgVectorRetriever implements VectorRetriever {

    static final double SIMILARITY_THRESHOLD = 0.72;

    private final VectorStore vectorStore;
    private final KnowledgeRetrievalMetrics metrics;
    private final com.opspilot.knowledge.repository.KnowledgeReadRepository readRepository;

    public PgVectorRetriever(VectorStore vectorStore, KnowledgeRetrievalMetrics metrics,
                             com.opspilot.knowledge.repository.KnowledgeReadRepository readRepository) {
        this.vectorStore = vectorStore;
        this.metrics = metrics;
        this.readRepository = readRepository;
    }

    @Override
    public List<RetrievalCandidate> retrieve(RetrievalQuery query, KnowledgeBaseScope scope, int candidateK) {
        return metrics.record("vector", () -> retrieveCandidates(query, scope, candidateK));
    }

    private List<RetrievalCandidate> retrieveCandidates(
        RetrievalQuery query,
        KnowledgeBaseScope scope,
        int candidateK
    ) {
        if (scope.documentIds().isEmpty()) return List.of();
        var versions = readRepository.selectVectorVersionIds(scope.documentIds());
        if (versions.isEmpty()) return List.of();
        var filter = new org.springframework.ai.vectorstore.filter.FilterExpressionBuilder();
        SearchRequest request = SearchRequest.builder()
            .query(query.query())
            .topK(candidateK)
            .similarityThreshold(SIMILARITY_THRESHOLD)
            .filterExpression(filter.in("documentVersionId", versions.toArray()).build())
            .build();
        List<Document> matches = vectorStore.similaritySearch(request);
        if (matches == null || matches.isEmpty()) {
            return List.of();
        }
        return java.util.stream.IntStream.range(0, matches.size())
            .mapToObj(index -> toCandidate(matches.get(index), index + 1, scope))
            .flatMap(java.util.Optional::stream)
            .filter(candidate -> versions.contains(candidate.documentVersionId()))
            .limit(candidateK)
            .toList();
    }

    private java.util.Optional<RetrievalCandidate> toCandidate(
        Document document,
        int vectorRank,
        KnowledgeBaseScope scope
    ) {
        if (document.getScore() == null || document.getScore() < SIMILARITY_THRESHOLD) {
            return java.util.Optional.empty();
        }
        Map<String, Object> metadata = document.getMetadata();
        String documentId = stringValue(metadata, "documentId");
        if (!scope.contains(documentId)) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new RetrievalCandidate(
            document.getId(),
            documentId,
            stringValue(metadata, "documentVersionId"),
            document.getText(),
            stringValue(metadata, "title"),
            stringValue(metadata, "section"),
            stringValue(metadata, "source"),
            null,
            vectorRank,
            false,
            null,
            document.getScore(),
            null,
            null,
            document.getScore()
        ));
    }

    private String stringValue(Map<String, Object> metadata, String key) {
        Object value = metadata.get(key);
        if (value == null || value.toString().isBlank()) {
            throw new IllegalArgumentException("知识分块缺少公共检索元数据: " + key);
        }
        return value.toString();
    }
}

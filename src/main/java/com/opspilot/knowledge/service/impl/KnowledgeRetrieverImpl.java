package com.opspilot.knowledge.service.impl;

import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** 使用统一的 VectorStore 契约检索知识，业务层不依赖 pgvector 的 SQL 细节。 */
@Service
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
public class KnowledgeRetrieverImpl implements KnowledgeRetriever {

    static final int TOP_K = 5;
    static final double SIMILARITY_THRESHOLD = 0.72;

    private final VectorStore vectorStore;

    public KnowledgeRetrieverImpl(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    /**
     * 阈值和数量同时下推到向量库，并在返回端再次防御性过滤。
     * 后者可防止替换 VectorStore 实现后把低相关片段误交给大模型。
     */
    @Override
    public List<KnowledgeCitation> search(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        SearchRequest request = SearchRequest.builder()
            .query(query.strip())
            .topK(TOP_K)
            .similarityThreshold(SIMILARITY_THRESHOLD)
            .build();
        List<Document> matches = vectorStore.similaritySearch(request);
        if (matches == null || matches.isEmpty()) {
            return List.of();
        }
        return matches.stream()
            .filter(document -> document.getScore() != null)
            .filter(document -> document.getScore() >= SIMILARITY_THRESHOLD)
            .limit(TOP_K)
            .map(this::toCitation)
            .toList();
    }

    private KnowledgeCitation toCitation(Document document) {
        Map<String, Object> metadata = document.getMetadata();
        return new KnowledgeCitation(
            longValue(metadata, "documentId"),
            stringValue(metadata, "title"),
            stringValue(metadata, "source"),
            stringValue(metadata, "section"),
            Math.toIntExact(longValue(metadata, "chunkIndex")),
            document.getText(),
            document.getScore()
        );
    }

    private long longValue(Map<String, Object> metadata, String key) {
        Object value = metadata.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    private String stringValue(Map<String, Object> metadata, String key) {
        Object value = metadata.get(key);
        if (value == null) {
            throw new IllegalArgumentException("知识分块缺少引用元数据: " + key);
        }
        return value.toString();
    }
}

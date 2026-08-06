package com.opspilot.knowledge.service.impl;

import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import com.opspilot.knowledge.config.KnowledgeRetrievalProperties;
import com.opspilot.knowledge.core.retrieval.AdaptiveRetriever;
import com.opspilot.knowledge.core.retrieval.ContextBudget;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import com.opspilot.knowledge.core.retrieval.RetrievalResult;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** 兼容既有调用方，同时让检索请求和候选统一经过知识库公共内核。 */
@Service
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
public class KnowledgeRetrieverImpl implements KnowledgeRetriever {

    private final AdaptiveRetriever adaptiveRetriever;
    private final KnowledgeRetrievalProperties properties;

    public KnowledgeRetrieverImpl(AdaptiveRetriever adaptiveRetriever, KnowledgeRetrievalProperties properties) {
        this.adaptiveRetriever = adaptiveRetriever;
        this.properties = properties;
    }

    /**
     * 旧接口没有调用方维度的权限参数，因此当前固定为 OpsPilot 全局知识库。
     * 旧调用方仍只接收引用列表；实际模式、RRF 与降级决策由公共 AdaptiveRetriever 收敛。
     */
    @Override
    public List<KnowledgeCitation> search(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        RetrievalQuery request = new RetrievalQuery(
            "opspilot",
            query.strip(),
            Map.of(),
            Map.of(),
            RetrievalMode.AUTO,
            properties.topK(),
            properties.candidateK(),
            new ContextBudget(
                properties.maxInputTokens(), properties.reservedOutputTokens(), properties.safetyMarginTokens()
            ),
            UUID.randomUUID().toString()
        );
        return retrieve(request).citations()
            .stream()
            .map(this::toCitation)
            .toList();
    }

    @Override
    public RetrievalResult retrieve(RetrievalQuery query) {
        return adaptiveRetriever.retrieve(query);
    }

    private KnowledgeCitation toCitation(com.opspilot.knowledge.core.domain.KnowledgeCitation candidate) {
        return new KnowledgeCitation(
            Long.parseLong(candidate.documentId()),
            candidate.title(),
            candidate.source(),
            candidate.section(),
            chunkIndex(candidate.chunkId()),
            candidate.content(),
            legacyScore(candidate)
        );
    }

    /** 旧 DTO 只有 similarity 字段；优先保留真实余弦分数，关键词/全文模式则返回其单源排序分数。 */
    private double legacyScore(com.opspilot.knowledge.core.domain.KnowledgeCitation citation) {
        if (citation.vectorSimilarity() != null) {
            return citation.vectorSimilarity();
        }
        if (citation.keywordScore() != null) {
            return citation.keywordScore();
        }
        return citation.finalScore() == null ? 0.0D : citation.finalScore();
    }

    private int chunkIndex(String chunkId) {
        int separator = chunkId.lastIndexOf(':');
        if (separator < 0 || separator == chunkId.length() - 1) {
            throw new IllegalArgumentException("知识分块 ID 不符合稳定 ID 格式: " + chunkId);
        }
        return Integer.parseInt(chunkId.substring(separator + 1));
    }
}

package com.opspilot.knowledge.service.impl;

import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import com.opspilot.knowledge.core.port.KnowledgeScopeResolver;
import com.opspilot.knowledge.core.port.VectorRetriever;
import com.opspilot.knowledge.core.retrieval.ContextBudget;
import com.opspilot.knowledge.core.retrieval.RetrievalCandidate;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** 兼容既有调用方，同时让检索请求和候选统一经过知识库公共内核。 */
@Service
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
public class KnowledgeRetrieverImpl implements KnowledgeRetriever {

    static final int TOP_K = 5;
    private final VectorRetriever vectorRetriever;
    private final KnowledgeScopeResolver scopeResolver;

    public KnowledgeRetrieverImpl(VectorRetriever vectorRetriever, KnowledgeScopeResolver scopeResolver) {
        this.vectorRetriever = vectorRetriever;
        this.scopeResolver = scopeResolver;
    }

    /**
     * 旧接口没有调用方维度的权限参数，因此当前固定为 OpsPilot 全局知识库。
     * 发布范围和向量阈值分别由 Scope Resolver、Vector Retriever Adapter 负责，业务层不绕过这些约束。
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
            RetrievalMode.VECTOR,
            TOP_K,
            TOP_K,
            new ContextBudget(8_192, 1_024, 512),
            UUID.randomUUID().toString()
        );
        return vectorRetriever.retrieve(request, scopeResolver.resolve(request), request.candidateK())
            .stream()
            .limit(TOP_K)
            .map(this::toCitation)
            .toList();
    }

    private KnowledgeCitation toCitation(RetrievalCandidate candidate) {
        return new KnowledgeCitation(
            Long.parseLong(candidate.documentId()),
            candidate.title(),
            candidate.source(),
            candidate.section(),
            chunkIndex(candidate.chunkId()),
            candidate.content(),
            candidate.vectorSimilarity()
        );
    }

    private int chunkIndex(String chunkId) {
        int separator = chunkId.lastIndexOf(':');
        if (separator < 0 || separator == chunkId.length() - 1) {
            throw new IllegalArgumentException("知识分块 ID 不符合稳定 ID 格式: " + chunkId);
        }
        return Integer.parseInt(chunkId.substring(separator + 1));
    }
}

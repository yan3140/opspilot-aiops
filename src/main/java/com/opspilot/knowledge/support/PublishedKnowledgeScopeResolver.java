package com.opspilot.knowledge.support;

import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.port.KnowledgeScopeResolver;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import com.opspilot.knowledge.repository.KnowledgeDocumentRepository;
import org.springframework.stereotype.Component;

/**
 * OpsPilot 当前只有一个全局知识库，但仍通过 Scope Resolver 把“已发布”约束交给公共内核。
 * 这样后续接入服务维度知识库或权限系统时，不必侵入向量召回器。
 */
@Component
public class PublishedKnowledgeScopeResolver implements KnowledgeScopeResolver {

    private final KnowledgeDocumentRepository documentRepository;

    public PublishedKnowledgeScopeResolver(KnowledgeDocumentRepository documentRepository) {
        this.documentRepository = documentRepository;
    }

    @Override
    public KnowledgeBaseScope resolve(RetrievalQuery query) {
        return new KnowledgeBaseScope(query.knowledgeBaseId(), documentRepository.selectPublishedDocumentIds());
    }
}

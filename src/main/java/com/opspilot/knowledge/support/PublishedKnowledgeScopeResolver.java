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
        if (!"opspilot".equals(query.knowledgeBaseId())) {
            throw new IllegalArgumentException("未知知识库: " + query.knowledgeBaseId());
        }
        if (!query.filters().keySet().stream().allMatch("documentIds"::equals)) {
            throw new IllegalArgumentException("不支持的硬过滤条件；服务、规则、环境请通过 queryContext 加权");
        }
        var published = documentRepository.selectPublishedDocumentIds();
        if (!query.filters().containsKey("documentIds")) {
            return new KnowledgeBaseScope(query.knowledgeBaseId(), published);
        }
        String explicit = query.filters().get("documentIds");
        if (!explicit.matches("[1-9][0-9]*(,[1-9][0-9]*)*")) {
            throw new IllegalArgumentException("documentIds 必须为逗号分隔的正整数");
        }
        var requested = new java.util.HashSet<>(java.util.List.of(explicit.split(",")));
        requested.retainAll(published);
        return new KnowledgeBaseScope(query.knowledgeBaseId(), requested);
    }
}

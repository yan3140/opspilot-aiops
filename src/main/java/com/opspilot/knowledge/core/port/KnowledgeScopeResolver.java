package com.opspilot.knowledge.core.port;

import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;

public interface KnowledgeScopeResolver {

    KnowledgeBaseScope resolve(RetrievalQuery query);
}

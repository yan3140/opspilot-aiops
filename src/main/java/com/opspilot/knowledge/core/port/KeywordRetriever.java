package com.opspilot.knowledge.core.port;

import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.retrieval.RetrievalCandidate;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;

import java.util.List;

public interface KeywordRetriever {

    List<RetrievalCandidate> retrieve(RetrievalQuery query, KnowledgeBaseScope scope, int candidateK);
}

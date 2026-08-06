package com.opspilot.knowledge.core.port;

import com.opspilot.knowledge.core.domain.IndexTask;
import com.opspilot.knowledge.core.domain.KnowledgeChunk;
import com.opspilot.knowledge.core.domain.KnowledgeDocumentVersion;

import java.util.List;

public interface KnowledgeIndexer {

    void index(KnowledgeDocumentVersion version, List<KnowledgeChunk> chunks, IndexTask task);

    void delete(KnowledgeDocumentVersion version, IndexTask task);
}

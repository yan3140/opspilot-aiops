package com.opspilot.knowledge.core.port;

import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.domain.KnowledgeChunk;

import java.util.List;

public interface FullContextSource {

    List<KnowledgeChunk> load(KnowledgeBaseScope scope);
}

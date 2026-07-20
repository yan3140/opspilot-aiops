package com.opspilot.knowledge.service;

import com.opspilot.knowledge.dto.KnowledgeCitation;
import java.util.List;

public interface KnowledgeRetriever {

    List<KnowledgeCitation> search(String query);
}

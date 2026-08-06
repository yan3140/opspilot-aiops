package com.opspilot.knowledge.core.port;

import com.opspilot.knowledge.core.domain.IndexAvailabilityPolicy;
import com.opspilot.knowledge.core.domain.KnowledgeDocumentVersion;

public interface IndexAvailabilityPolicyProvider {

    IndexAvailabilityPolicy policyFor(KnowledgeDocumentVersion version);
}

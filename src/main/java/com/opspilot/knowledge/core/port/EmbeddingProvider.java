package com.opspilot.knowledge.core.port;

import com.opspilot.knowledge.core.domain.IndexIdentity;

public interface EmbeddingProvider {

    float[] embed(String text);

    IndexIdentity indexIdentity();
}

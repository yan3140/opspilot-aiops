package com.opspilot.knowledge.core.port;

import com.opspilot.knowledge.core.retrieval.ExactSignal;

import java.util.List;

public interface ExactSignalExtractor {

    List<ExactSignal> extract(String query);
}

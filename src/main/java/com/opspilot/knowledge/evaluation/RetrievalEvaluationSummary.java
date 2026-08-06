package com.opspilot.knowledge.evaluation;

import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import java.util.Map;

/** 离线评测汇总；比例均以 0 到 1 表示，耗时采用毫秒。 */
public record RetrievalEvaluationSummary(
    long totalCases,
    double recallAtK,
    double precisionAtK,
    double meanReciprocalRank,
    double ndcgAtK,
    double citationAccuracy,
    double noResultRate,
    double degradedRate,
    Map<RetrievalMode, Long> selectedModeCounts,
    long p95RetrievalMillis,
    Map<String, Long> p95SourceMillis
) {

    public RetrievalEvaluationSummary {
        selectedModeCounts = Map.copyOf(selectedModeCounts);
        p95SourceMillis = Map.copyOf(p95SourceMillis);
    }
}

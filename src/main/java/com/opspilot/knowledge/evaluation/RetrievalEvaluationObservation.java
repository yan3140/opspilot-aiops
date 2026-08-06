package com.opspilot.knowledge.evaluation;

import com.opspilot.knowledge.core.retrieval.RetrievalResult;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 一次评测执行的实际结果；来源耗时可由索引/检索 Adapter 在评测运行器中填入。 */
public record RetrievalEvaluationObservation(
    RetrievalEvaluationCase evaluationCase,
    RetrievalResult retrievalResult,
    Map<String, Long> sourceElapsedMillis
) {

    public RetrievalEvaluationObservation {
        Objects.requireNonNull(evaluationCase, "evaluationCase must not be null");
        Objects.requireNonNull(retrievalResult, "retrievalResult must not be null");
        Map<String, Long> copiedTimings = new LinkedHashMap<>();
        Objects.requireNonNull(sourceElapsedMillis, "sourceElapsedMillis must not be null").forEach((source, elapsed) -> {
            if (source == null || source.isBlank() || elapsed == null || elapsed < 0) {
                throw new IllegalArgumentException("sourceElapsedMillis must contain nonblank sources and nonnegative values");
            }
            copiedTimings.put(source, elapsed);
        });
        sourceElapsedMillis = Map.copyOf(copiedTimings);
    }
}

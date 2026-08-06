package com.opspilot.knowledge.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.opspilot.knowledge.core.domain.KnowledgeCitation;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import com.opspilot.knowledge.core.retrieval.RetrievalResult;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class KnowledgeRetrievalEvaluatorTest {

    private final KnowledgeRetrievalEvaluator evaluator = new KnowledgeRetrievalEvaluator();

    @Test
    void shouldCalculateRankMetricsCitationAccuracyModesAndTimingPercentiles() {
        var first = new RetrievalEvaluationObservation(
            new RetrievalEvaluationCase("pool-exhausted", Set.of("doc-1"), Set.of("pool"), Set.of("chunk-1")),
            result(RetrievalMode.HYBRID, true, 10, citation("chunk-1", "doc-1", "pool"), citation("chunk-x", "doc-x", "other")),
            Map.of("embedding", 7L, "keyword", 3L, "vector", 4L)
        );
        var second = new RetrievalEvaluationObservation(
            new RetrievalEvaluationCase("slow-query", Set.of("doc-2"), Set.of("sql"), Set.of("chunk-2")),
            result(RetrievalMode.EXACT, false, 40, citation("chunk-x", "doc-x", "other"), citation("chunk-2", "doc-2", "sql")),
            Map.of("embedding", 8L, "keyword", 9L, "vector", 6L)
        );

        RetrievalEvaluationSummary summary = evaluator.evaluate(List.of(first, second));

        assertThat(summary.recallAtK()).isEqualTo(1.0);
        assertThat(summary.precisionAtK()).isEqualTo(0.5);
        assertThat(summary.meanReciprocalRank()).isCloseTo(0.75, within(0.0001));
        assertThat(summary.ndcgAtK()).isCloseTo(0.8154, within(0.001));
        assertThat(summary.citationAccuracy()).isEqualTo(0.5);
        assertThat(summary.noResultRate()).isZero();
        assertThat(summary.degradedRate()).isEqualTo(0.5);
        assertThat(summary.selectedModeCounts()).containsEntry(RetrievalMode.HYBRID, 1L)
            .containsEntry(RetrievalMode.EXACT, 1L);
        assertThat(summary.p95RetrievalMillis()).isEqualTo(40L);
        assertThat(summary.p95SourceMillis()).containsEntry("embedding", 8L)
            .containsEntry("keyword", 9L)
            .containsEntry("vector", 6L);
    }

    private RetrievalResult result(
        RetrievalMode selectedMode,
        boolean degraded,
        long elapsedMillis,
        KnowledgeCitation... citations
    ) {
        return new RetrievalResult(
            RetrievalMode.AUTO,
            selectedMode,
            List.of(citations),
            degraded,
            List.of(),
            elapsedMillis,
            "evaluation-trace"
        );
    }

    private KnowledgeCitation citation(String chunkId, String documentId, String section) {
        return new KnowledgeCitation(
            chunkId, documentId, "version-1", "runbook", section, "runbook.md", "content",
            null, null, null, null, null, null, false, null
        );
    }
}

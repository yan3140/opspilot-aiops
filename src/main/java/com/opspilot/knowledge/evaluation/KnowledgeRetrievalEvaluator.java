package com.opspilot.knowledge.evaluation;

import com.opspilot.knowledge.core.domain.KnowledgeCitation;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 统一计算离线 RAG 指标。它不调用检索器，只解释标注答案与既有检索结果，
 * 从而让参数调优与线上基础设施隔离，并避免把评测答案写回知识库。
 */
public final class KnowledgeRetrievalEvaluator {

    public RetrievalEvaluationSummary evaluate(List<RetrievalEvaluationObservation> observations) {
        List<RetrievalEvaluationObservation> cases = List.copyOf(
            Objects.requireNonNull(observations, "observations must not be null")
        );
        if (cases.isEmpty()) {
            return new RetrievalEvaluationSummary(0, 0, 0, 0, 0, 0, 0, 0, Map.of(), 0, Map.of());
        }

        long expectedCitations = 0;
        long retrievedCitations = 0;
        long relevantCitations = 0;
        long noResultCases = 0;
        long degradedCases = 0;
        double reciprocalRankTotal = 0;
        double ndcgTotal = 0;
        Map<RetrievalMode, Long> selectedModes = new LinkedHashMap<>();
        List<Long> retrievalElapsedMillis = new ArrayList<>();
        Map<String, List<Long>> sourceElapsedMillis = new LinkedHashMap<>();

        for (RetrievalEvaluationObservation observation : cases) {
            var evaluationCase = observation.evaluationCase();
            var result = observation.retrievalResult();
            List<KnowledgeCitation> citations = result.citations();
            expectedCitations += evaluationCase.expectedCitationIds().size();
            retrievedCitations += citations.size();
            if (citations.isEmpty()) {
                noResultCases++;
            }
            if (result.degraded()) {
                degradedCases++;
            }
            selectedModes.merge(result.selectedMode(), 1L, Long::sum);
            retrievalElapsedMillis.add(result.totalElapsedMillis());
            observation.sourceElapsedMillis().forEach((source, elapsed) ->
                sourceElapsedMillis.computeIfAbsent(source, ignored -> new ArrayList<>()).add(elapsed)
            );

            long relevantForCase = 0;
            int firstRelevantRank = 0;
            double dcg = 0;
            for (int index = 0; index < citations.size(); index++) {
                if (!isExpectedCitation(citations.get(index), evaluationCase)) {
                    continue;
                }
                relevantForCase++;
                if (firstRelevantRank == 0) {
                    firstRelevantRank = index + 1;
                }
                dcg += 1.0D / log2(index + 2);
            }
            relevantCitations += relevantForCase;
            if (firstRelevantRank > 0) {
                reciprocalRankTotal += 1.0D / firstRelevantRank;
            }
            ndcgTotal += normalizedDcg(dcg, evaluationCase.expectedCitationIds().size(), citations.size());
        }

        Map<String, Long> sourceP95 = new LinkedHashMap<>();
        sourceElapsedMillis.forEach((source, elapsed) -> sourceP95.put(source, percentile95(elapsed)));
        return new RetrievalEvaluationSummary(
            cases.size(),
            ratio(relevantCitations, expectedCitations),
            ratio(relevantCitations, retrievedCitations),
            reciprocalRankTotal / cases.size(),
            ndcgTotal / cases.size(),
            ratio(relevantCitations, retrievedCitations),
            ratio(noResultCases, cases.size()),
            ratio(degradedCases, cases.size()),
            selectedModes,
            percentile95(retrievalElapsedMillis),
            sourceP95
        );
    }

    private boolean isExpectedCitation(KnowledgeCitation citation, RetrievalEvaluationCase evaluationCase) {
        return evaluationCase.expectedCitationIds().contains(citation.chunkId())
            && (evaluationCase.expectedDocumentIds().isEmpty()
                || evaluationCase.expectedDocumentIds().contains(citation.documentId()))
            && (evaluationCase.expectedSections().isEmpty()
                || evaluationCase.expectedSections().contains(citation.section()));
    }

    private double normalizedDcg(double dcg, int expectedCount, int returnedCount) {
        double idealDcg = 0;
        for (int rank = 1; rank <= Math.min(expectedCount, returnedCount); rank++) {
            idealDcg += 1.0D / log2(rank + 1);
        }
        return idealDcg == 0 ? 0 : dcg / idealDcg;
    }

    private long percentile95(List<Long> values) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Long> sorted = values.stream().sorted().toList();
        int index = Math.ceil(sorted.size() * 0.95D) > 0 ? (int) Math.ceil(sorted.size() * 0.95D) - 1 : 0;
        return sorted.get(index);
    }

    private double ratio(long numerator, long denominator) {
        return denominator == 0 ? 0 : (double) numerator / denominator;
    }

    private double log2(int value) {
        return Math.log(value) / Math.log(2);
    }
}

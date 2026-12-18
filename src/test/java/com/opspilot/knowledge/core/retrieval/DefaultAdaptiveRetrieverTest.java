package com.opspilot.knowledge.core.retrieval;

import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.domain.KnowledgeChunk;
import com.opspilot.knowledge.core.port.ExactSignalExtractor;
import com.opspilot.knowledge.core.port.FullContextSource;
import com.opspilot.knowledge.core.port.KeywordRetriever;
import com.opspilot.knowledge.core.port.KnowledgeScopeResolver;
import com.opspilot.knowledge.core.port.TokenCounter;
import com.opspilot.knowledge.core.port.VectorRetriever;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultAdaptiveRetrieverTest {

    @Test
    void shouldPreferExactRetrievalWhenExactSignalExists() {
        RetrievalCandidate candidate = candidate("exact", true);
        FakeKeywordRetriever keyword = new FakeKeywordRetriever(List.of(candidate));
        FakeVectorRetriever vector = new FakeVectorRetriever(List.of());

        RetrievalResult result = retriever(keyword, vector, query(RetrievalMode.AUTO), List.of(), true)
                .retrieve(query(RetrievalMode.AUTO));

        assertThat(result.selectedMode()).isEqualTo(RetrievalMode.EXACT);
        assertThat(result.citations()).extracting(citation -> citation.chunkId())
                .containsExactly("exact");
        assertThat(vector.called).isFalse();
    }

    @Test
    void shouldUseHybridWithoutLoadingFullContextForAuto() {
        KnowledgeChunk chunk = new KnowledgeChunk(
                "chunk-1", "doc-1", "version-1", 0, "short context", "title", "section", "source", Map.of());

        RetrievalResult result = retriever(
                new FakeKeywordRetriever(List.of()),
                new FakeVectorRetriever(List.of()),
                query(RetrievalMode.AUTO),
                List.of(chunk),
                false).retrieve(query(RetrievalMode.AUTO));

        assertThat(result.selectedMode()).isEqualTo(RetrievalMode.HYBRID);
        assertThat(result.degraded()).isFalse();
        assertThat(result.citations()).isEmpty();
    }

    @Test
    void autoMustNeverReadTheFullLibrary() {
        var retriever = new DefaultAdaptiveRetriever(scope -> { throw new AssertionError("full scan"); },
            (q, s, k) -> List.of(candidate("hit", false)), (q, s, k) -> List.of(),
            q -> new KnowledgeBaseScope("kb-1", java.util.Set.of("doc-1")), String::length,
            q -> List.of(), new RrfRankFusion.Config(1, 1, 60, 5, 2));
        assertThat(retriever.retrieve(query(RetrievalMode.AUTO)).degraded()).isFalse();
    }

    @Test
    void exactMissMustSearchOriginalQuestionWithHybrid() {
        var queries = new java.util.ArrayList<String>();
        var retriever = new DefaultAdaptiveRetriever(scope -> List.of(),
            (q, s, k) -> { queries.add(q.query()); return List.of(); },
            (q, s, k) -> List.of(candidate("semantic", false)),
            q -> new KnowledgeBaseScope("kb-1", java.util.Set.of("doc-1")), String::length,
            q -> List.of(new ExactSignal(ExactMatchType.ERROR_CODE, "POOL_TIMEOUT")),
            new RrfRankFusion.Config(1, 1, 60, 5, 2));
        var result = retriever.retrieve(query(RetrievalMode.AUTO));
        assertThat(queries).containsExactly("POOL_TIMEOUT", "线程池");
        assertThat(result.selectedMode()).isEqualTo(RetrievalMode.HYBRID);
        assertThat(result.degraded()).isFalse();
        assertThat(result.citations()).hasSize(1);
    }

    @Test
    void singleSourceMustSkipOversizedChunkAndContinue() {
        var large = new RetrievalCandidate("large", "doc-1", "v1", "x".repeat(2000),
            "title", "section", "source", null, null, false, null, null, 1.0, null, 1.0);
        var keyword = new FakeKeywordRetriever(List.of(large, candidate("fits", false)));
        var result = retriever(keyword, new FakeVectorRetriever(List.of()), query(RetrievalMode.KEYWORD),
            List.of(), false).retrieve(query(RetrievalMode.KEYWORD));
        assertThat(result.citations()).extracting(c -> c.chunkId()).containsExactly("fits");
        assertThat(result.degraded()).isFalse();
    }

    @Test
    void fullContextRequiresExplicitDocumentsAndBudgetFallbackIsNotFailure() {
        var keyword = new FakeKeywordRetriever(List.of(candidate("fits", false)));
        var chunk = new KnowledgeChunk("large", "doc-1", "v1", 0, "x".repeat(2000),
            "title", "section", "source", Map.of());
        var engine = retriever(keyword, new FakeVectorRetriever(List.of()), query(RetrievalMode.FULL_CONTEXT),
            List.of(chunk), false);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> engine.retrieve(query(RetrievalMode.FULL_CONTEXT)))
            .isInstanceOf(IllegalArgumentException.class);
        var explicit = new RetrievalQuery("kb-1", "pool", Map.of(), Map.of("documentIds", "1"),
            RetrievalMode.FULL_CONTEXT, 5, 10, new ContextBudget(1000, 100, 100), "trace");
        var result = engine.retrieve(explicit);
        assertThat(result.selectedMode()).isEqualTo(RetrievalMode.HYBRID);
        assertThat(result.degraded()).isFalse();
        assertThat(result.selectionReasons()).contains(SelectionReason.FULL_CONTEXT_OVER_BUDGET);
    }

    @Test
    void fullContextKeepsAllSpecifiedChunksEvenBeyondTopK() {
        var chunks = java.util.stream.IntStream.range(0, 6).mapToObj(i -> new KnowledgeChunk("c" + i,
            "doc-1", "v1", i, "body" + i, "title", "section", "source", Map.of())).toList();
        var explicit = new RetrievalQuery("kb-1", "pool", Map.of(), Map.of("documentIds", "1"),
            RetrievalMode.FULL_CONTEXT, 1, 10, new ContextBudget(10000, 100, 100), "trace");
        var result = retriever(new FakeKeywordRetriever(List.of()), new FakeVectorRetriever(List.of()),
            explicit, chunks, false).retrieve(explicit);
        assertThat(result.citations()).hasSize(6);
        assertThat(result.degraded()).isFalse();
    }

    @Test
    void shouldDegradeToKeywordWhenVectorRetrieverFails() {
        FakeKeywordRetriever keyword = new FakeKeywordRetriever(List.of(candidate("keyword", false)));
        FakeVectorRetriever vector = new FakeVectorRetriever(List.of());
        vector.failure = new IllegalStateException("vector unavailable");

        RetrievalResult result = retriever(keyword, vector, query(RetrievalMode.HYBRID), List.of(), false)
                .retrieve(query(RetrievalMode.HYBRID));

        assertThat(result.selectedMode()).isEqualTo(RetrievalMode.KEYWORD);
        assertThat(result.degraded()).isTrue();
        assertThat(result.degradationReasons()).contains(DegradationReason.VECTOR_UNAVAILABLE);
    }

    private DefaultAdaptiveRetriever retriever(FakeKeywordRetriever keyword,
                                               FakeVectorRetriever vector,
                                               RetrievalQuery query,
                                               List<KnowledgeChunk> chunks,
                                               boolean exactSignal) {
        FullContextSource contextSource = scope -> chunks;
        KnowledgeScopeResolver scopeResolver = ignored -> new KnowledgeBaseScope(query.knowledgeBaseId(), List.of("doc-1").stream().collect(java.util.stream.Collectors.toSet()));
        TokenCounter tokenCounter = String::length;
        ExactSignalExtractor signals = ignored -> exactSignal
                ? List.of(new ExactSignal(ExactMatchType.IDENTIFIER, "pool"))
                : List.of();
        return new DefaultAdaptiveRetriever(
                contextSource,
                keyword,
                vector,
                scopeResolver,
                tokenCounter,
                signals,
                new RrfRankFusion.Config(1.0, 1.0, 60, 5, 2));
    }

    private RetrievalQuery query(RetrievalMode mode) {
        return new RetrievalQuery(
                "kb-1", "线程池", Map.of(), Map.of(), mode, 5, 10,
                new ContextBudget(1000, 100, 100), "trace-1");
    }

    private RetrievalCandidate candidate(String id, boolean exact) {
        return new RetrievalCandidate(
                id, "doc-1", "version-1", "content", "title", "section", "source",
                null, null, exact, exact ? ExactMatchType.IDENTIFIER : null,
                0.8, 0.7, null, null);
    }

    private static final class FakeKeywordRetriever implements KeywordRetriever {
        private final List<RetrievalCandidate> candidates;

        private FakeKeywordRetriever(List<RetrievalCandidate> candidates) {
            this.candidates = candidates;
        }

        @Override
        public List<RetrievalCandidate> retrieve(RetrievalQuery query, KnowledgeBaseScope scope, int candidateK) {
            return candidates;
        }
    }

    private static final class FakeVectorRetriever implements VectorRetriever {
        private final List<RetrievalCandidate> candidates;
        private RuntimeException failure;
        private boolean called;

        private FakeVectorRetriever(List<RetrievalCandidate> candidates) {
            this.candidates = candidates;
        }

        @Override
        public List<RetrievalCandidate> retrieve(RetrievalQuery query, KnowledgeBaseScope scope, int candidateK) {
            called = true;
            if (failure != null) {
                throw failure;
            }
            return candidates;
        }
    }
}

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
    void shouldUseFullContextForSmallAutomaticKnowledgeScope() {
        KnowledgeChunk chunk = new KnowledgeChunk(
                "chunk-1", "doc-1", "version-1", 0, "short context", "title", "section", "source", Map.of());

        RetrievalResult result = retriever(
                new FakeKeywordRetriever(List.of()),
                new FakeVectorRetriever(List.of()),
                query(RetrievalMode.AUTO),
                List.of(chunk),
                false).retrieve(query(RetrievalMode.AUTO));

        assertThat(result.selectedMode()).isEqualTo(RetrievalMode.FULL_CONTEXT);
        assertThat(result.degraded()).isFalse();
        assertThat(result.citations()).extracting(citation -> citation.chunkId())
                .containsExactly("chunk-1");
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

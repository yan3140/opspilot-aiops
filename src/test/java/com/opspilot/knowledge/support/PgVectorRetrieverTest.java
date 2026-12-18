package com.opspilot.knowledge.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.retrieval.ContextBudget;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

@ExtendWith(MockitoExtension.class)
class PgVectorRetrieverTest {

    @Mock
    private VectorStore vectorStore;

    @Mock
    private KnowledgeRetrievalMetrics metrics;

    @Test
    void shouldMapOnlyScopedVersionedVectorCandidates() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
            document("101:00000000-0000-0000-0000-000000000001:0", 101L,
                "00000000-0000-0000-0000-000000000001", 0.95),
            document("102:00000000-0000-0000-0000-000000000002:0", 102L,
                "00000000-0000-0000-0000-000000000002", 0.99),
            document("101:00000000-0000-0000-0000-000000000003:0", 101L,
                "00000000-0000-0000-0000-000000000003", 0.99)
        ));
        when(metrics.record(org.mockito.ArgumentMatchers.eq("vector"), any())).thenAnswer(invocation ->
            ((java.util.function.Supplier<?>) invocation.getArgument(1)).get()
        );
        var repository = org.mockito.Mockito.mock(com.opspilot.knowledge.repository.KnowledgeReadRepository.class);
        when(repository.selectVectorVersionIds(java.util.Set.of("101")))
            .thenReturn(List.of("00000000-0000-0000-0000-000000000001"));
        PgVectorRetriever retriever = new PgVectorRetriever(vectorStore, metrics, repository);

        var candidates = retriever.retrieve(
            query(),
            new KnowledgeBaseScope("opspilot", java.util.Set.of("101")),
            7
        );

        ArgumentCaptor<SearchRequest> requestCaptor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(requestCaptor.capture());
        assertThat(requestCaptor.getValue().getQuery()).isEqualTo("订单接口延迟升高");
        assertThat(requestCaptor.getValue().getTopK()).isEqualTo(7);
        assertThat(requestCaptor.getValue().getFilterExpression()).isNotNull();
        assertThat(requestCaptor.getValue().getSimilarityThreshold()).isEqualTo(0.72);
        assertThat(candidates).singleElement()
            .extracting(candidate -> candidate.documentId(), candidate -> candidate.documentVersionId(),
                candidate -> candidate.vectorRank(), candidate -> candidate.vectorSimilarity())
            .containsExactly("101", "00000000-0000-0000-0000-000000000001", 1, 0.95);
    }

    private RetrievalQuery query() {
        return new RetrievalQuery(
            "opspilot",
            "订单接口延迟升高",
            Map.of(),
            Map.of(),
            RetrievalMode.VECTOR,
            5,
            7,
            new ContextBudget(8_192, 1_024, 512),
            "trace-1"
        );
    }

    private Document document(String id, Long documentId, String versionId, double score) {
        return Document.builder()
            .id(id)
            .text("证据片段")
            .metadata(Map.of(
                "documentId", documentId,
                "documentVersionId", versionId,
                "title", "订单服务手册",
                "source", "runbook.md",
                "section", "排查",
                "chunkIndex", 0
            ))
            .score(score)
            .build();
    }
}

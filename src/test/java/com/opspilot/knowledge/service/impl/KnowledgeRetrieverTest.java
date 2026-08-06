package com.opspilot.knowledge.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.port.KnowledgeScopeResolver;
import com.opspilot.knowledge.core.port.VectorRetriever;
import com.opspilot.knowledge.core.retrieval.RetrievalCandidate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class KnowledgeRetrieverTest {

    @Mock
    private VectorRetriever vectorRetriever;

    @Mock
    private KnowledgeScopeResolver scopeResolver;

    @Test
    void shouldRequestTopFiveAtThresholdAndReturnImmutableCitations() {
        when(scopeResolver.resolve(any())).thenReturn(new KnowledgeBaseScope("opspilot", Set.of("100")));
        when(vectorRetriever.retrieve(any(), any(), any(Integer.class))).thenReturn(List.of(
            candidate(0, 0.95),
            candidate(1, 0.91),
            candidate(2, 0.87),
            candidate(3, 0.83),
            candidate(4, 0.79),
            candidate(5, 0.75)
        ));
        KnowledgeRetrieverImpl retriever = new KnowledgeRetrieverImpl(vectorRetriever, scopeResolver);

        List<KnowledgeCitation> citations = retriever.search("订单接口延迟升高");

        assertThat(citations).hasSize(5);
        assertThat(citations.getFirst())
            .extracting(
                KnowledgeCitation::documentId,
                KnowledgeCitation::title,
                KnowledgeCitation::source,
                KnowledgeCitation::section,
                KnowledgeCitation::chunkIndex,
                KnowledgeCitation::content,
                KnowledgeCitation::similarity
            )
            .containsExactly(100L, "订单服务手册", "runbook.md", "排查", 0, "证据片段 0", 0.95);
        assertThatThrownBy(() -> citations.add(citations.getFirst()))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void shouldReturnEmptyListWhenVectorStoreHasNoMatch() {
        when(scopeResolver.resolve(any())).thenReturn(new KnowledgeBaseScope("opspilot", Set.of()));
        when(vectorRetriever.retrieve(any(), any(), any(Integer.class))).thenReturn(List.of());
        KnowledgeRetrieverImpl retriever = new KnowledgeRetrieverImpl(vectorRetriever, scopeResolver);

        List<KnowledgeCitation> citations = retriever.search("不存在的故障");

        assertThat(citations).isEmpty();
    }

    private RetrievalCandidate candidate(int index, double score) {
        return new RetrievalCandidate(
            "100:00000000-0000-0000-0000-000000000001:" + index,
            "100",
            "00000000-0000-0000-0000-000000000001",
            "证据片段 " + index,
            "订单服务手册",
            "排查",
            "runbook.md",
            null,
            index + 1,
            false,
            null,
            score,
            null,
            null,
            score
        );
    }
}

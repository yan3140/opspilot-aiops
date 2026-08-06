package com.opspilot.knowledge.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.config.KnowledgeRetrievalProperties;
import com.opspilot.knowledge.core.retrieval.AdaptiveRetriever;
import com.opspilot.knowledge.core.retrieval.DegradationReason;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import com.opspilot.knowledge.core.retrieval.RetrievalResult;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class KnowledgeRetrieverTest {

    @Mock
    private AdaptiveRetriever adaptiveRetriever;

    @Test
    void shouldDelegateAutoRequestToSharedAdaptiveRetrieverAndKeepLegacyCitationContract() {
        when(adaptiveRetriever.retrieve(any())).thenReturn(new RetrievalResult(
            RetrievalMode.AUTO,
            RetrievalMode.HYBRID,
            List.of(coreCitation(0, 0.95), coreCitation(1, 0.91)),
            false,
            List.of(),
            12,
            "trace-1"
        ));
        KnowledgeRetrieverImpl retriever = new KnowledgeRetrieverImpl(adaptiveRetriever, properties());

        List<KnowledgeCitation> citations = retriever.search("订单接口延迟升高");

        ArgumentCaptor<com.opspilot.knowledge.core.retrieval.RetrievalQuery> request =
            ArgumentCaptor.forClass(com.opspilot.knowledge.core.retrieval.RetrievalQuery.class);
        verify(adaptiveRetriever).retrieve(request.capture());
        assertThat(request.getValue().requestedMode()).isEqualTo(RetrievalMode.AUTO);
        assertThat(request.getValue().topK()).isEqualTo(5);
        assertThat(request.getValue().candidateK()).isEqualTo(10);
        assertThat(citations).hasSize(2);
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
    void shouldReturnEmptyListForBlankQueryWithoutCallingAdaptiveRetriever() {
        KnowledgeRetrieverImpl retriever = new KnowledgeRetrieverImpl(adaptiveRetriever, properties());

        List<KnowledgeCitation> citations = retriever.search("  ");

        assertThat(citations).isEmpty();
    }

    private KnowledgeRetrievalProperties properties() {
        return new KnowledgeRetrievalProperties(5, 10, 8_192, 1_024, 512, 60, 1.0, 1.0, 2);
    }

    private com.opspilot.knowledge.core.domain.KnowledgeCitation coreCitation(int index, double score) {
        return new com.opspilot.knowledge.core.domain.KnowledgeCitation(
            "100:00000000-0000-0000-0000-000000000001:" + index,
            "100",
            "00000000-0000-0000-0000-000000000001",
            "订单服务手册",
            "排查",
            "runbook.md",
            "证据片段 " + index,
            score,
            null,
            null,
            score,
            false,
            null
        );
    }
}

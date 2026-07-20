package com.opspilot.knowledge.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.opspilot.knowledge.dto.KnowledgeCitation;
import java.util.ArrayList;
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
class KnowledgeRetrieverTest {

    @Mock
    private VectorStore vectorStore;

    @Test
    void shouldRequestTopFiveAtThresholdAndReturnImmutableCitations() {
        List<Document> matches = new ArrayList<>();
        for (int index = 0; index < 7; index++) {
            matches.add(match(index, 0.95 - index * 0.04));
        }
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(matches);
        KnowledgeRetrieverImpl retriever = new KnowledgeRetrieverImpl(vectorStore);

        List<KnowledgeCitation> citations = retriever.search("订单接口延迟升高");

        ArgumentCaptor<SearchRequest> requestCaptor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(requestCaptor.capture());
        assertThat(requestCaptor.getValue().getQuery()).isEqualTo("订单接口延迟升高");
        assertThat(requestCaptor.getValue().getTopK()).isEqualTo(5);
        assertThat(requestCaptor.getValue().getSimilarityThreshold()).isEqualTo(0.72);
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
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        KnowledgeRetrieverImpl retriever = new KnowledgeRetrieverImpl(vectorStore);

        List<KnowledgeCitation> citations = retriever.search("不存在的故障");

        assertThat(citations).isEmpty();
    }

    private Document match(int index, double score) {
        return Document.builder()
            .id("00000000-0000-0000-0000-00000000000" + index)
            .text("证据片段 " + index)
            .metadata(Map.of(
                "documentId", 100L + index,
                "title", "订单服务手册",
                "source", "runbook.md",
                "section", "排查",
                "chunkIndex", index
            ))
            .score(score)
            .build();
    }
}

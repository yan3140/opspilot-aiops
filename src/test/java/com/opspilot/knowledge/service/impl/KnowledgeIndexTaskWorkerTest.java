package com.opspilot.knowledge.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.opspilot.knowledge.entity.KnowledgeDocumentVersionEntity;
import com.opspilot.knowledge.entity.KnowledgeIndexTaskEntity;
import com.opspilot.knowledge.repository.KnowledgeDocumentVersionRepository;
import com.opspilot.knowledge.support.KnowledgeChunker;
import com.opspilot.knowledge.support.KnowledgeRetrievalMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.vectorstore.VectorStore;

@ExtendWith(MockitoExtension.class)
class KnowledgeIndexTaskWorkerTest {

    @Mock
    private KnowledgeDocumentVersionRepository versionRepository;

    @Mock
    private KnowledgeIndexTaskStateService stateService;

    @Mock
    private KnowledgeChunker chunker;

    @Mock
    private VectorStore vectorStore;

    @Test
    void shouldPublishVersionOnlyAfterAsyncVectorWriteCompletes() {
        UUID versionId = UUID.randomUUID();
        KnowledgeDocumentVersionEntity version = KnowledgeDocumentVersionEntity.received(
            11L, "hash", "手册", "# 手册\n检查连接池", "upload://hash/runbook.md"
        );
        KnowledgeIndexTaskEntity task = KnowledgeIndexTaskEntity.index(11L, versionId);
        when(versionRepository.selectById(versionId)).thenReturn(version);
        when(chunker.chunk(anyLong(), any(), any(), any(), any())).thenReturn(List.of());
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        KnowledgeIndexTaskWorker worker = new KnowledgeIndexTaskWorker(
            stateService, versionRepository, chunker, vectorStore, new KnowledgeRetrievalMetrics(meterRegistry)
        );

        worker.process(task);

        verify(stateService).markKeywordReady(task.id());
        verify(vectorStore).add(List.of());
        verify(stateService).complete(task.id());
        assertThat(meterRegistry.find("opspilot.knowledge.embedding.duration").timer()).isNotNull();
    }
}

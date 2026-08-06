package com.opspilot.knowledge.service.impl;

import com.opspilot.knowledge.entity.KnowledgeDocumentVersionEntity;
import com.opspilot.knowledge.entity.KnowledgeIndexTaskEntity;
import com.opspilot.knowledge.repository.KnowledgeDocumentVersionRepository;
import com.opspilot.knowledge.support.KnowledgeChunker;
import com.opspilot.knowledge.support.KnowledgeRetrievalMetrics;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 事务外执行切块、embedding 和 pgvector 写入。进程崩溃时租约到期可由其他 worker 重新领取。
 */
@Service
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
@ConditionalOnProperty(name = "opspilot.knowledge.index-worker.enabled", havingValue = "true", matchIfMissing = true)
public class KnowledgeIndexTaskWorker {

    private static final Logger LOG = LoggerFactory.getLogger(KnowledgeIndexTaskWorker.class);
    private static final int BATCH_SIZE = 10;
    private final KnowledgeIndexTaskStateService stateService;
    private final KnowledgeDocumentVersionRepository versionRepository;
    private final KnowledgeChunker chunker;
    private final VectorStore vectorStore;
    private final KnowledgeRetrievalMetrics retrievalMetrics;
    private final String workerId = UUID.randomUUID().toString();

    public KnowledgeIndexTaskWorker(
        KnowledgeIndexTaskStateService stateService,
        KnowledgeDocumentVersionRepository versionRepository,
        KnowledgeChunker chunker,
        VectorStore vectorStore,
        KnowledgeRetrievalMetrics retrievalMetrics
    ) {
        this.stateService = stateService;
        this.versionRepository = versionRepository;
        this.chunker = chunker;
        this.vectorStore = vectorStore;
        this.retrievalMetrics = retrievalMetrics;
    }

    @Scheduled(fixedDelay = 500)
    public void processAvailable() {
        for (KnowledgeIndexTaskEntity task : stateService.claimAvailable(workerId, BATCH_SIZE)) {
            process(task);
        }
    }

    public void process(KnowledgeIndexTaskEntity task) {
        try {
            KnowledgeDocumentVersionEntity version = versionRepository.selectById(task.documentVersionId());
            if (version == null) {
                throw new IllegalStateException("索引任务引用的文档版本不存在");
            }
            stateService.markKeywordReady(task.id());
            List<Document> chunks = chunker.chunk(
                version.documentId(), version.id(), version.title(), version.sourceUri(), version.content()
            );
            retrievalMetrics.recordEmbedding(() -> {
                vectorStore.add(chunks);
                return null;
            });
            stateService.complete(task.id());
        } catch (Exception exception) {
            LOG.warn("知识文档向量索引失败，taskId={}, error={}", task.id(), exception.toString());
            stateService.fail(task.id(), exception.getMessage());
        }
    }
}

package com.opspilot.knowledge.support;

import com.opspilot.knowledge.core.domain.KnowledgeChunk;
import com.opspilot.knowledge.core.ingest.ChunkDraft;
import com.opspilot.knowledge.core.ingest.ChunkingPolicy;
import com.opspilot.knowledge.core.ingest.MarkdownChunker;
import com.opspilot.knowledge.core.ingest.ParsedDocument;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

/**
 * 将公共 MarkdownChunker 的无框架结果映射为 Spring AI Document。
 * 这里是 OpsPilot Adapter，稳定 Chunk ID 和标题重叠等语义仍由公共内核决定。
 */
@Component
public class KnowledgeChunker {

    private final MarkdownChunker coreChunker;
    private final ChunkingPolicy policy;

    public KnowledgeChunker() {
        this(700, 100);
    }

    public KnowledgeChunker(int targetSize, int overlapSize) {
        this.coreChunker = new MarkdownChunker();
        this.policy = new ChunkingPolicy(targetSize, overlapSize, "markdown-heading-v1");
    }

    public List<Document> chunk(long documentId, UUID documentVersionId, String title, String source, String content) {
        String versionId = documentVersionId.toString();
        return coreChunker.chunk(new ParsedDocument(title, source, content), policy).stream()
            .map(draft -> toSpringDocument(documentId, versionId, draft))
            .toList();
    }

    private Document toSpringDocument(long documentId, String documentVersionId, ChunkDraft draft) {
        String chunkId = KnowledgeChunk.stableId(Long.toString(documentId), documentVersionId, draft.chunkIndex());
        Map<String, Object> metadata = Map.of(
            "documentId", documentId,
            "documentVersionId", documentVersionId,
            "title", draft.metadata().get("title"),
            "source", draft.metadata().get("source"),
            "section", draft.section(),
            "chunkIndex", draft.chunkIndex()
        );
        return Document.builder().id(chunkId).text(draft.content()).metadata(metadata).build();
    }
}

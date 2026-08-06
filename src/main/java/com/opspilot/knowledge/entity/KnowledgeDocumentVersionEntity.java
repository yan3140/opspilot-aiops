package com.opspilot.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.opspilot.knowledge.core.domain.DocumentVersionStatus;
import com.opspilot.knowledge.core.domain.IndexAvailability;
import com.opspilot.knowledge.core.domain.IndexAvailabilityPolicy;
import com.opspilot.knowledge.core.domain.IndexAvailabilityState;
import com.opspilot.knowledge.core.domain.IndexIdentity;
import com.opspilot.knowledge.core.domain.IndexProfile;
import java.time.Instant;
import java.util.UUID;

/**
 * 版本是索引和引用的一致性边界。当前桥接阶段仅启用向量索引，
 * 但仍完整记录索引快照，避免后续关键词索引接入时改写旧版本语义。
 */
@TableName("knowledge_document_version")
public class KnowledgeDocumentVersionEntity {

    private static final IndexAvailabilityPolicy AVAILABILITY_POLICY = new IndexAvailabilityPolicy(true, false, true);

    @TableId(type = IdType.INPUT)
    private UUID id;

    private Long documentId;
    private int versionNo;
    private String contentHash;
    private String title;
    private String content;
    private String sourceUri;
    private DocumentVersionStatus status;
    private boolean keywordEnabled;
    private boolean vectorEnabled;
    private IndexAvailabilityState keywordAvailability;
    private IndexAvailabilityState vectorAvailability;
    private String embeddingProvider;
    private String embeddingModel;
    private int embeddingDimensions;
    private String chunkingPolicyVersion;
    private String keywordSchemaVersion;
    private Instant createdAt;

    protected KnowledgeDocumentVersionEntity() {
    }

    public static KnowledgeDocumentVersionEntity received(
        Long documentId,
        String contentHash,
        String title,
        String content,
        String sourceUri
    ) {
        IndexProfile profile = new IndexProfile(true, true);
        IndexIdentity identity = new IndexIdentity(
            "spring-ai",
            "configured-at-runtime",
            1536,
            "markdown-heading-v1",
            "pg-trgm-v1"
        );
        IndexAvailability availability = IndexAvailability.from(
            profile,
            IndexAvailabilityState.NOT_REQUIRED,
            IndexAvailabilityState.PENDING
        );
        var entity = new KnowledgeDocumentVersionEntity();
        entity.id = UUID.randomUUID();
        entity.documentId = documentId;
        entity.versionNo = 1;
        entity.contentHash = contentHash;
        entity.title = title;
        entity.content = content;
        entity.sourceUri = sourceUri;
        entity.status = DocumentVersionStatus.RECEIVED;
        entity.keywordEnabled = profile.keywordEnabled();
        entity.vectorEnabled = profile.vectorEnabled();
        entity.keywordAvailability = availability.keyword();
        entity.vectorAvailability = availability.vector();
        entity.embeddingProvider = identity.embeddingProvider();
        entity.embeddingModel = identity.embeddingModel();
        entity.embeddingDimensions = identity.embeddingDimensions();
        entity.chunkingPolicyVersion = identity.chunkingPolicyVersion();
        entity.keywordSchemaVersion = identity.keywordSchemaVersion();
        entity.createdAt = Instant.now();
        return entity;
    }

    public UUID id() {
        return id;
    }

    public DocumentVersionStatus status() {
        return status;
    }

    public Long documentId() { return documentId; }
    public int versionNo() { return versionNo; }
    public String title() { return title; }
    public String content() { return content; }
    public String sourceUri() { return sourceUri; }

    public void startIndexing() {
        if (status == DocumentVersionStatus.INDEXING) {
            return;
        }
        transitionTo(DocumentVersionStatus.INDEXING);
    }

    public void markVectorReady() {
        vectorAvailability = IndexAvailabilityState.READY;
        resolveIndexStatus();
    }

    /** pg_trgm 索引由 PostgreSQL 随数据写入维护，worker 只在版本可被关键词检索后确认可用性。 */
    public void markKeywordReady() {
        keywordAvailability = IndexAvailabilityState.READY;
        resolveIndexStatus();
    }

    public void markVectorFailed() {
        vectorAvailability = IndexAvailabilityState.FAILED;
        resolveIndexStatus();
    }

    public void retryVectorIndex() {
        vectorAvailability = IndexAvailabilityState.PENDING;
        resolveIndexStatus();
    }

    private void resolveIndexStatus() {
        DocumentVersionStatus target = AVAILABILITY_POLICY.resolveStatus(
            new IndexAvailability(keywordAvailability, vectorAvailability)
        );
        if (status != target) {
            transitionTo(target);
        }
    }

    private void transitionTo(DocumentVersionStatus target) {
        if (!status.canTransitionTo(target)) {
            throw new IllegalStateException("知识文档版本状态迁移不合法: " + status + " -> " + target);
        }
        status = target;
    }
}

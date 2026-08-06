package com.opspilot.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.opspilot.shared.persistence.UuidTypeHandler;
import java.time.Instant;
import java.util.UUID;

/** 完整知识文档是去重与引用的根记录，向量分块通过 metadata 中的 documentId 关联它。 */
@TableName(value = "knowledge_document", autoResultMap = true)
public class KnowledgeDocumentEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sourceUri;

    private String contentHash;

    private String title;

    private String content;

    private String sourceType;

    @TableField(typeHandler = UuidTypeHandler.class)
    private UUID currentVersionId;

    private Instant createdAt;

    private Instant updatedAt;

    protected KnowledgeDocumentEntity() {
    }

    public static KnowledgeDocumentEntity create(String sourceUri, String contentHash, String title, String content) {
        KnowledgeDocumentEntity entity = new KnowledgeDocumentEntity();
        entity.sourceUri = sourceUri;
        entity.contentHash = contentHash;
        entity.title = title;
        entity.content = content;
        entity.sourceType = "UPLOAD";
        entity.createdAt = Instant.now();
        entity.updatedAt = entity.createdAt;
        return entity;
    }

    public Long id() {
        return id;
    }

    public String sourceUri() {
        return sourceUri;
    }

    public String title() {
        return title;
    }

    public UUID currentVersionId() {
        return currentVersionId;
    }

    /** 只有版本已完成本次同步索引写入后才能切换发布指针。 */
    public void publish(UUID versionId) {
        currentVersionId = versionId;
        updatedAt = Instant.now();
    }
}

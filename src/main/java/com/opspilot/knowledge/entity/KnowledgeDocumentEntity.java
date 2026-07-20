package com.opspilot.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;

/** 完整知识文档是去重与引用的根记录，向量分块通过 metadata 中的 documentId 关联它。 */
@TableName("knowledge_document")
public class KnowledgeDocumentEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sourceUri;

    private String contentHash;

    private String title;

    private String content;

    private Instant createdAt;

    protected KnowledgeDocumentEntity() {
    }

    public static KnowledgeDocumentEntity create(String sourceUri, String contentHash, String title, String content) {
        KnowledgeDocumentEntity entity = new KnowledgeDocumentEntity();
        entity.sourceUri = sourceUri;
        entity.contentHash = contentHash;
        entity.title = title;
        entity.content = content;
        entity.createdAt = Instant.now();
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
}

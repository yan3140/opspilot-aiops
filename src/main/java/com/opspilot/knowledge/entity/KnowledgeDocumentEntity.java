package com.opspilot.knowledge.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 完整知识文档是去重与引用的根记录，向量分块通过 metadata 中的 documentId 关联它。 */
@Entity
@Table(name = "knowledge_document")
public class KnowledgeDocumentEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "source_uri", nullable = false, unique = true)
    private String sourceUri;

    @Column(name = "content_hash", nullable = false, unique = true, length = 64)
    private String contentHash;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String content;

    @Column(name = "created_at", nullable = false)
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

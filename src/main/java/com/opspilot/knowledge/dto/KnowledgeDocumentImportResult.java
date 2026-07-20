package com.opspilot.knowledge.dto;

/** chunkCount 表示本次新写入的分块数；重复文档不会再次向量化，因此为 0。 */
public record KnowledgeDocumentImportResult(
    long documentId,
    String title,
    String source,
    int chunkCount,
    boolean duplicate
) {
}

package com.opspilot.knowledge.dto;

import com.opspilot.knowledge.core.domain.DocumentVersionStatus;
import java.util.UUID;

/** 上传结果必须说明实际发布版本，避免客户端把逻辑文档误当成可立即检索的内容。 */
public record KnowledgeDocumentImportResult(
    long documentId,
    String title,
    String source,
    Integer chunkCount,
    boolean duplicate,
    UUID versionId,
    DocumentVersionStatus status,
    UUID taskId
) {
}

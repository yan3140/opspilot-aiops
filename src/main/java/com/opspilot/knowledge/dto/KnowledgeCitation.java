package com.opspilot.knowledge.dto;

/**
 * 一条可追溯的知识库引用。诊断结论只能引用真实检索结果，不能自行拼造来源。
 */
public record KnowledgeCitation(
    long documentId,
    String title,
    String source,
    String section,
    int chunkIndex,
    String content,
    double similarity
) {
}

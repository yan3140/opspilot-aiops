package com.opspilot.knowledge.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 公共检索内核所需的 OpsPilot 运行参数，避免把候选数量和 RRF 常量写死在业务服务中。 */
@ConfigurationProperties(prefix = "opspilot.knowledge.retrieval")
public record KnowledgeRetrievalProperties(
    int topK,
    int candidateK,
    long maxInputTokens,
    long reservedOutputTokens,
    long safetyMarginTokens,
    int rrfRankConstant,
    double keywordWeight,
    double vectorWeight,
    int maxChunksPerDocument
) {

    public KnowledgeRetrievalProperties {
        if (topK < 1 || candidateK < topK || maxInputTokens < 0 || reservedOutputTokens < 0
            || safetyMarginTokens < 0 || reservedOutputTokens + safetyMarginTokens > maxInputTokens
            || rrfRankConstant < 0 || maxChunksPerDocument < 1 || keywordWeight < 0 || vectorWeight < 0
            || keywordWeight + vectorWeight == 0) {
            throw new IllegalArgumentException("知识检索配置不合法");
        }
    }
}

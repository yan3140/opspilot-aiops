package com.opspilot.knowledge.core.domain;

import com.opspilot.knowledge.core.retrieval.ExactMatchType;

import java.util.Objects;

/** 对外引用模型；finalScore 只表示最终排序分数，不冒充向量相似度。 */
public record KnowledgeCitation(
        String chunkId,
        String documentId,
        String documentVersionId,
        String title,
        String section,
        String source,
        String content,
        Integer keywordRank,
        Integer vectorRank,
        Double vectorSimilarity,
        Double keywordScore,
        Double rrfScore,
        Double finalScore,
        boolean exactMatch,
        ExactMatchType exactType
) {
    public KnowledgeCitation {
        requireText(chunkId, "chunkId");
        requireText(documentId, "documentId");
        requireText(documentVersionId, "documentVersionId");
        requireText(title, "title");
        requireText(section, "section");
        requireText(source, "source");
        Objects.requireNonNull(content, "content must not be null");
        validateRank(keywordRank, "keywordRank");
        validateRank(vectorRank, "vectorRank");
        validateScore(vectorSimilarity, "vectorSimilarity");
        validateScore(keywordScore, "keywordScore");
        validateScore(rrfScore, "rrfScore");
        validateScore(finalScore, "finalScore");
    }

    /** 保留上一版构造签名，避免已有 Adapter 在尚未消费 rank 时发生源代码兼容性中断。 */
    public KnowledgeCitation(
        String chunkId,
        String documentId,
        String documentVersionId,
        String title,
        String section,
        String source,
        String content,
        Double vectorSimilarity,
        Double keywordScore,
        Double rrfScore,
        Double finalScore,
        boolean exactMatch,
        ExactMatchType exactType
    ) {
        this(
            chunkId, documentId, documentVersionId, title, section, source, content, null, null,
            vectorSimilarity, keywordScore, rrfScore, finalScore, exactMatch, exactType
        );
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name + " must not be null").isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static void validateScore(Double value, String name) {
        if (value != null && !Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    private static void validateRank(Integer value, String name) {
        if (value != null && value < 1) {
            throw new IllegalArgumentException(name + " must start at 1");
        }
    }
}

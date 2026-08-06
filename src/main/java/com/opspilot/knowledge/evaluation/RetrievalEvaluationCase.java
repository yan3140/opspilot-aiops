package com.opspilot.knowledge.evaluation;

import java.util.Objects;
import java.util.Set;

/** 一条离线检索标注：期望引用 ID 是 Recall、MRR 和引用准确率的唯一判定事实。 */
public record RetrievalEvaluationCase(
    String id,
    Set<String> expectedDocumentIds,
    Set<String> expectedSections,
    Set<String> expectedCitationIds
) {

    public RetrievalEvaluationCase {
        if (Objects.requireNonNull(id, "id must not be null").isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        expectedDocumentIds = Set.copyOf(Objects.requireNonNull(expectedDocumentIds, "expectedDocumentIds must not be null"));
        expectedSections = Set.copyOf(Objects.requireNonNull(expectedSections, "expectedSections must not be null"));
        expectedCitationIds = Set.copyOf(Objects.requireNonNull(expectedCitationIds, "expectedCitationIds must not be null"));
        if (expectedCitationIds.isEmpty()) {
            throw new IllegalArgumentException("expectedCitationIds must not be empty");
        }
    }
}

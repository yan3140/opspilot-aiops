package com.opspilot.knowledge.entity;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.knowledge.core.domain.DocumentVersionStatus;
import org.junit.jupiter.api.Test;

class KnowledgeDocumentVersionEntityTest {

    @Test
    void shouldPublishPartialReadyWhenKeywordIndexSucceedsButVectorIndexFails() {
        KnowledgeDocumentVersionEntity version = KnowledgeDocumentVersionEntity.received(
            8L, "hash", "连接池手册", "HIKARI_POOL_EXHAUSTED", "upload://hash/runbook.md"
        );

        version.startIndexing();
        version.markKeywordReady();
        version.markVectorFailed();

        assertThat(version.status()).isEqualTo(DocumentVersionStatus.PARTIAL_READY);
        version.retryVectorIndex();
        assertThat(version.status()).isEqualTo(DocumentVersionStatus.INDEXING);
        version.markVectorReady();
        assertThat(version.status()).isEqualTo(DocumentVersionStatus.READY);
    }
}

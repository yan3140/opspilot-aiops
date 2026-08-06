package com.opspilot.knowledge.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

class KnowledgeChunkerTest {

    private final KnowledgeChunker chunker = new KnowledgeChunker(700, 100);

    @Test
    void shouldSplitMarkdownOnHeadingBoundariesAndKeepRequiredMetadata() {
        String longBody = "A".repeat(820);
        String markdown = "# 故障概览\n" + longBody + "\n## 排查步骤\n检查订单服务和数据库连接。";

        UUID versionId = UUID.randomUUID();
        List<Document> chunks = chunker.chunk(42L, versionId, "订单服务手册", "runbook.md", markdown);

        assertThat(chunks).hasSize(3);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.getText()).hasSizeLessThanOrEqualTo(700);
            assertThat(chunk.getMetadata())
                .containsKeys("documentId", "documentVersionId", "title", "source", "section", "chunkIndex")
                .containsEntry("documentId", 42L)
                .containsEntry("documentVersionId", versionId.toString())
                .containsEntry("title", "订单服务手册")
                .containsEntry("source", "runbook.md");
        });
        assertThat(chunks).extracting(chunk -> chunk.getMetadata().get("section"))
            .containsExactly("故障概览", "故障概览", "排查步骤");
        assertThat(chunks).extracting(chunk -> chunk.getMetadata().get("chunkIndex"))
            .containsExactly(0, 1, 2);

        String firstBody = chunks.get(0).getText().substring("故障概览\n".length());
        String secondBody = chunks.get(1).getText().substring("故障概览\n".length());
        assertThat(secondBody).startsWith(firstBody.substring(firstBody.length() - 100));
    }

    @Test
    void shouldUseDocumentTitleAsSectionForExtractedPdfText() {
        List<Document> chunks = chunker.chunk(
            7L,
            UUID.randomUUID(),
            "数据库恢复手册",
            "database-recovery.pdf",
            "连接数耗尽时先检查连接池，再确认数据库活动会话。"
        );

        assertThat(chunks).singleElement().satisfies(chunk -> {
            assertThat(chunk.getText()).isEqualTo("数据库恢复手册\n连接数耗尽时先检查连接池，再确认数据库活动会话。");
            assertThat(chunk.getMetadata()).containsEntry("section", "数据库恢复手册");
        });
    }
}

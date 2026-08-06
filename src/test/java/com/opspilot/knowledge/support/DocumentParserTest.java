package com.opspilot.knowledge.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.opspilot.knowledge.core.ingest.ParsedDocument;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

class DocumentParserTest {

    private final DocumentParser parser = new DocumentParser();

    @Test
    void shouldParseMarkdownAndUseFirstHeadingAsTitle() {
        byte[] bytes = "# 订单服务运行手册\n\n## 排查\n检查连接池。".getBytes(StandardCharsets.UTF_8);

        ParsedDocument parsed = parser.parse("runbook.md", bytes);

        assertThat(parsed.title()).isEqualTo("订单服务运行手册");
        assertThat(parsed.source()).isEqualTo("runbook.md");
        assertThat(parsed.content()).contains("## 排查", "检查连接池");
    }

    @Test
    void shouldExtractTextFromPdfWithTika() throws Exception {
        byte[] bytes = createPdf("Database recovery guide");

        ParsedDocument parsed = parser.parse("database-recovery.pdf", bytes);

        assertThat(parsed.title()).isEqualTo("database-recovery");
        assertThat(parsed.source()).isEqualTo("database-recovery.pdf");
        assertThat(parsed.content()).contains("Database recovery guide");
    }

    @Test
    void shouldRejectAFileThatOnlySpoofsThePdfExtension() {
        assertThatThrownBy(() -> parser.parse("fake.pdf", "not a pdf".getBytes(StandardCharsets.UTF_8)))
            .isInstanceOf(com.opspilot.knowledge.exception.InvalidKnowledgeDocumentException.class)
            .hasMessageContaining("PDF");
    }

    private byte[] createPdf(String text) throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 720);
                content.showText(text);
                content.endText();
            }
            document.save(output);
            return output.toByteArray();
        }
    }
}

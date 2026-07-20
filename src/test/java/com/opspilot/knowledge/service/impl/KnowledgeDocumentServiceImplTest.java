package com.opspilot.knowledge.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.opspilot.knowledge.dto.KnowledgeDocumentImportResult;
import com.opspilot.knowledge.entity.KnowledgeDocumentEntity;
import com.opspilot.knowledge.exception.InvalidKnowledgeDocumentException;
import com.opspilot.knowledge.repository.KnowledgeDocumentRepository;
import com.opspilot.knowledge.support.DocumentParser;
import com.opspilot.knowledge.support.KnowledgeChunker;
import com.opspilot.knowledge.support.ParsedKnowledgeDocument;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class KnowledgeDocumentServiceImplTest {

    @Mock
    private KnowledgeDocumentRepository repository;

    @Mock
    private DocumentParser parser;

    @Mock
    private KnowledgeChunker chunker;

    @Mock
    private VectorStore vectorStore;

    @Test
    void shouldPersistParsedDocumentAndWriteChunksToVectorStore() {
        byte[] bytes = "# 手册\n检查连接池".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "runbook.md", "text/markdown", bytes);
        ParsedKnowledgeDocument parsed = new ParsedKnowledgeDocument("手册", "runbook.md", "# 手册\n检查连接池");
        KnowledgeDocumentEntity saved = KnowledgeDocumentEntity.create(
            "upload://hash/runbook.md", "hash", parsed.title(), parsed.content()
        );
        ReflectionTestUtils.setField(saved, "id", 11L);
        Document chunk = Document.builder()
            .id("40b69b2a-18a8-36ab-9627-8ba01a3391d7")
            .text("手册\n检查连接池")
            .metadata(Map.of(
                "documentId", 11L,
                "title", "手册",
                "source", "runbook.md",
                "section", "手册",
                "chunkIndex", 0
            ))
            .build();
        when(repository.findByContentHash(anyString())).thenReturn(Optional.empty());
        when(parser.parse("runbook.md", bytes)).thenReturn(parsed);
        when(repository.saveAndFlush(any(KnowledgeDocumentEntity.class))).thenReturn(saved);
        when(chunker.chunk(11L, parsed.title(), parsed.source(), parsed.content())).thenReturn(List.of(chunk));
        KnowledgeDocumentServiceImpl service = service();

        KnowledgeDocumentImportResult result = service.importDocument(file);

        assertThat(result).isEqualTo(new KnowledgeDocumentImportResult(11L, "手册", "runbook.md", 1, false));
        verify(vectorStore).add(List.of(chunk));
    }

    @Test
    void shouldReturnExistingDocumentWithoutParsingOrEmbeddingDuplicateBytes() {
        byte[] bytes = "same content".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "copy.md", "text/markdown", bytes);
        KnowledgeDocumentEntity existing = KnowledgeDocumentEntity.create(
            "upload://hash/original.md", "hash", "原手册", "same content"
        );
        ReflectionTestUtils.setField(existing, "id", 9L);
        when(repository.findByContentHash(anyString())).thenReturn(Optional.of(existing));

        KnowledgeDocumentImportResult result = service().importDocument(file);

        assertThat(result.duplicate()).isTrue();
        assertThat(result.documentId()).isEqualTo(9L);
        verify(parser, never()).parse(anyString(), any());
        verify(vectorStore, never()).add(any());
    }

    @Test
    void shouldRejectUnsupportedOrOversizedFilesBeforeParsing() {
        KnowledgeDocumentServiceImpl service = service();
        MockMultipartFile textFile = new MockMultipartFile("file", "notes.txt", "text/plain", "x".getBytes());
        MockMultipartFile oversized = new MockMultipartFile(
            "file", "large.md", "text/markdown", new byte[10 * 1024 * 1024 + 1]
        );

        assertThatThrownBy(() -> service.importDocument(textFile))
            .isInstanceOf(InvalidKnowledgeDocumentException.class)
            .hasMessageContaining("Markdown 或 PDF");
        assertThatThrownBy(() -> service.importDocument(oversized))
            .isInstanceOf(InvalidKnowledgeDocumentException.class)
            .hasMessageContaining("10MB");
        verify(parser, never()).parse(anyString(), any());
    }

    private KnowledgeDocumentServiceImpl service() {
        return new KnowledgeDocumentServiceImpl(repository, parser, chunker, vectorStore);
    }
}

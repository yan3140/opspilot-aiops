package com.opspilot.knowledge.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.opspilot.knowledge.dto.KnowledgeDocumentImportResult;
import com.opspilot.knowledge.entity.KnowledgeDocumentEntity;
import com.opspilot.knowledge.entity.KnowledgeDocumentVersionEntity;
import com.opspilot.knowledge.entity.KnowledgeIndexTaskEntity;
import com.opspilot.knowledge.exception.InvalidKnowledgeDocumentException;
import com.opspilot.knowledge.repository.KnowledgeDocumentRepository;
import com.opspilot.knowledge.repository.KnowledgeDocumentVersionRepository;
import com.opspilot.knowledge.repository.KnowledgeIndexTaskRepository;
import com.opspilot.knowledge.support.DocumentParser;
import com.opspilot.knowledge.support.KnowledgeChunker;
import com.opspilot.knowledge.core.domain.DocumentVersionStatus;
import com.opspilot.knowledge.core.ingest.ParsedDocument;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class KnowledgeDocumentServiceImplTest {

    @Mock
    private KnowledgeDocumentRepository repository;

    @Mock
    private KnowledgeDocumentVersionRepository versionRepository;

    @Mock
    private KnowledgeIndexTaskRepository taskRepository;

    @Mock
    private DocumentParser parser;

    @Mock
    private KnowledgeChunker chunker;

    @Mock
    private VectorStore vectorStore;

    @Test
    void shouldPersistReceivedVersionAndDurableIndexTaskWithoutCallingVectorStore() {
        byte[] bytes = "# 手册\n检查连接池".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "runbook.md", "text/markdown", bytes);
        ParsedDocument parsed = new ParsedDocument("手册", "runbook.md", "# 手册\n检查连接池");
        UUID versionId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        when(repository.selectByContentHash(anyString())).thenReturn(Optional.empty());
        when(parser.parse("runbook.md", bytes)).thenReturn(parsed);
        when(repository.insert(any(KnowledgeDocumentEntity.class))).thenAnswer(invocation -> {
            KnowledgeDocumentEntity inserted = invocation.getArgument(0, KnowledgeDocumentEntity.class);
            ReflectionTestUtils.setField(inserted, "id", 11L);
            return 1;
        });
        when(versionRepository.insert(any(KnowledgeDocumentVersionEntity.class))).thenAnswer(invocation -> {
            KnowledgeDocumentVersionEntity inserted = invocation.getArgument(0, KnowledgeDocumentVersionEntity.class);
            ReflectionTestUtils.setField(inserted, "id", versionId);
            return 1;
        });
        when(taskRepository.insert(any(KnowledgeIndexTaskEntity.class))).thenAnswer(invocation -> {
            KnowledgeIndexTaskEntity inserted = invocation.getArgument(0, KnowledgeIndexTaskEntity.class);
            ReflectionTestUtils.setField(inserted, "id", taskId);
            return 1;
        });
        KnowledgeDocumentServiceImpl service = service();

        KnowledgeDocumentImportResult result = service.importDocument(file);

        assertThat(result.documentId()).isEqualTo(11L);
        assertThat(result.versionId()).isEqualTo(versionId);
        assertThat(result.taskId()).isEqualTo(taskId);
        assertThat(result.status()).isEqualTo(DocumentVersionStatus.RECEIVED);
        assertThat(result.chunkCount()).isNull();
        assertThat(result.duplicate()).isFalse();
        verify(taskRepository).insert(any(KnowledgeIndexTaskEntity.class));
        verify(chunker, never()).chunk(anyLong(), any(), anyString(), anyString(), anyString());
        verify(vectorStore, never()).add(any());
        verify(versionRepository, never()).updateById(any(KnowledgeDocumentVersionEntity.class));
        verify(repository, never()).updateById(any(KnowledgeDocumentEntity.class));
    }

    @Test
    void shouldReturnExistingDocumentWithoutParsingOrEmbeddingDuplicateBytes() {
        byte[] bytes = "same content".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "copy.md", "text/markdown", bytes);
        KnowledgeDocumentEntity existing = KnowledgeDocumentEntity.create(
            "upload://hash/original.md", "hash", "原手册", "same content"
        );
        ReflectionTestUtils.setField(existing, "id", 9L);
        when(repository.selectByContentHash(anyString())).thenReturn(Optional.of(existing));

        KnowledgeDocumentImportResult result = service().importDocument(file);

        assertThat(result.duplicate()).isTrue();
        assertThat(result.documentId()).isEqualTo(9L);
        verify(parser, never()).parse(anyString(), any());
        verify(vectorStore, never()).add(any());
        verify(versionRepository, never()).insert(any(KnowledgeDocumentVersionEntity.class));
        verify(taskRepository, never()).insert(any(KnowledgeIndexTaskEntity.class));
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
        return new KnowledgeDocumentServiceImpl(repository, versionRepository, taskRepository, parser);
    }
}

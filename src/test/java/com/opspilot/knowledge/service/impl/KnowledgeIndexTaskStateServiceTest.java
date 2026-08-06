package com.opspilot.knowledge.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.opspilot.knowledge.core.domain.DocumentVersionStatus;
import com.opspilot.knowledge.entity.KnowledgeDocumentEntity;
import com.opspilot.knowledge.entity.KnowledgeDocumentVersionEntity;
import com.opspilot.knowledge.entity.KnowledgeIndexTaskEntity;
import com.opspilot.knowledge.repository.KnowledgeDocumentRepository;
import com.opspilot.knowledge.repository.KnowledgeDocumentVersionRepository;
import com.opspilot.knowledge.repository.KnowledgeIndexTaskRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import java.sql.Timestamp;
import java.time.Instant;

@ExtendWith(MockitoExtension.class)
class KnowledgeIndexTaskStateServiceTest {

    @Mock
    private KnowledgeIndexTaskRepository taskRepository;

    @Mock
    private KnowledgeDocumentRepository documentRepository;

    @Mock
    private KnowledgeDocumentVersionRepository versionRepository;

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldNotPublishLateOldVersionOverCurrentNewerVersion() {
        KnowledgeDocumentEntity document = KnowledgeDocumentEntity.create("upload://doc", "hash", "手册", "内容");
        ReflectionTestUtils.setField(document, "id", 9L);
        KnowledgeDocumentVersionEntity oldVersion = version(9L, 1);
        KnowledgeDocumentVersionEntity currentVersion = version(9L, 2);
        oldVersion.startIndexing();
        document.publish(currentVersion.id());
        KnowledgeIndexTaskEntity task = KnowledgeIndexTaskEntity.index(9L, oldVersion.id());

        when(taskRepository.selectById(task.id())).thenReturn(task);
        when(versionRepository.selectById(oldVersion.id())).thenReturn(oldVersion);
        when(documentRepository.selectById(9L)).thenReturn(document);
        when(versionRepository.selectById(currentVersion.id())).thenReturn(currentVersion);

        stateService().complete(task.id());

        verify(documentRepository, never()).updateById(any(KnowledgeDocumentEntity.class));
        verify(versionRepository).updateById(oldVersion);
        verify(taskRepository).updateById(task);
    }

    @Test
    void shouldPublishKeywordReadyVersionWhenVectorTaskEventuallyDeadLetters() {
        KnowledgeDocumentEntity document = KnowledgeDocumentEntity.create("upload://doc", "hash", "手册", "内容");
        ReflectionTestUtils.setField(document, "id", 10L);
        KnowledgeDocumentVersionEntity version = version(10L, 1);
        version.startIndexing();
        version.markKeywordReady();
        KnowledgeIndexTaskEntity task = KnowledgeIndexTaskEntity.index(10L, version.id());
        task.claim("worker-1");
        task.claim("worker-2");
        task.claim("worker-3");
        when(taskRepository.selectById(task.id())).thenReturn(task);
        when(versionRepository.selectById(version.id())).thenReturn(version);
        when(documentRepository.selectById(10L)).thenReturn(document);

        stateService().fail(task.id(), "embedding unavailable");

        assertThat(version.status()).isEqualTo(DocumentVersionStatus.PARTIAL_READY);
        verify(documentRepository).updateById(document);
        verify(taskRepository).updateById(task);
    }

    private KnowledgeIndexTaskStateService stateService() {
        when(jdbcTemplate.queryForObject("SELECT CURRENT_TIMESTAMP", Timestamp.class))
            .thenReturn(Timestamp.from(Instant.now()));
        return new KnowledgeIndexTaskStateService(taskRepository, documentRepository, versionRepository, jdbcTemplate);
    }

    private KnowledgeDocumentVersionEntity version(long documentId, int versionNo) {
        KnowledgeDocumentVersionEntity version = KnowledgeDocumentVersionEntity.received(
            documentId, UUID.randomUUID().toString(), "手册", "内容", "upload://doc"
        );
        ReflectionTestUtils.setField(version, "versionNo", versionNo);
        return version;
    }
}

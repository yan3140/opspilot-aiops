package com.opspilot.knowledge.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.opspilot.knowledge.core.domain.DocumentVersionStatus;
import com.opspilot.knowledge.dto.KnowledgeDocumentImportResult;
import com.opspilot.knowledge.service.KnowledgeDocumentService;
import com.opspilot.knowledge.service.KnowledgeIndexTaskService;
import java.util.UUID;
import com.opspilot.shared.api.GlobalApiExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.multipart.MultipartFile;

@ExtendWith(MockitoExtension.class)
class KnowledgeControllerTest {

    @Mock
    private KnowledgeDocumentService service;

    @Mock
    private KnowledgeIndexTaskService taskService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(service, taskService))
            .setControllerAdvice(new GlobalApiExceptionHandler())
            .build();
    }

    @Test
    void shouldExposeMultipartUploadWithUnifiedResponse() throws Exception {
        when(service.importDocument(any(MultipartFile.class)))
            .thenReturn(new KnowledgeDocumentImportResult(
                12L, "订单手册", "runbook.md", null, false, UUID.randomUUID(), DocumentVersionStatus.RECEIVED,
                UUID.randomUUID()
            ));
        MockMultipartFile file = new MockMultipartFile(
            "file", "runbook.md", "text/markdown", "# 订单手册".getBytes()
        );

        mockMvc.perform(multipart("/api/v1/knowledge/documents").file(file))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.code").value("SUCCESS"))
            .andExpect(jsonPath("$.message").value("知识文档已导入"))
            .andExpect(jsonPath("$.data.documentId").value(12))
            .andExpect(jsonPath("$.data.status").value("RECEIVED"));
    }

    @Test
    void shouldReturnBadRequestWhenFilePartIsMissing() throws Exception {
        mockMvc.perform(multipart("/api/v1/knowledge/documents"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void shouldReplayDeadLetterIndexTaskThroughOperationsEndpoint() throws Exception {
        UUID taskId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/knowledge/index-tasks/{taskId}/replay", taskId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("SUCCESS"))
            .andExpect(jsonPath("$.message").value("知识索引任务已重新入队"));

        verify(taskService).replay(taskId);
    }
}

package com.opspilot.knowledge.controller;

import com.opspilot.knowledge.dto.KnowledgeDocumentImportResult;
import com.opspilot.knowledge.service.KnowledgeDocumentService;
import com.opspilot.knowledge.service.KnowledgeIndexTaskService;
import java.util.UUID;
import com.opspilot.shared.api.ApiResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/knowledge")
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
public class KnowledgeController {

    private final KnowledgeDocumentService service;
    private final KnowledgeIndexTaskService taskService;

    public KnowledgeController(KnowledgeDocumentService service, KnowledgeIndexTaskService taskService) {
        this.service = service;
        this.taskService = taskService;
    }

    @PostMapping(path = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<KnowledgeDocumentImportResult>> upload(
        @RequestPart("file") MultipartFile file
    ) {
        KnowledgeDocumentImportResult result = service.importDocument(file);
        String message = result.duplicate() ? "知识文档已存在" : "知识文档已导入";
        HttpStatus status = result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(ApiResponse.success(message, result));
    }

    /** 死信任务只能由显式运维操作重放，避免失败任务被无限循环自动执行。 */
    @PostMapping("/index-tasks/{taskId}/replay")
    public ApiResponse<Void> replay(@PathVariable UUID taskId) {
        taskService.replay(taskId);
        return ApiResponse.success("知识索引任务已重新入队", null);
    }
}

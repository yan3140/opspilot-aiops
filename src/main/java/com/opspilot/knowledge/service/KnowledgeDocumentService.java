package com.opspilot.knowledge.service;

import com.opspilot.knowledge.dto.KnowledgeDocumentImportResult;
import org.springframework.web.multipart.MultipartFile;

public interface KnowledgeDocumentService {

    KnowledgeDocumentImportResult importDocument(MultipartFile file);
}

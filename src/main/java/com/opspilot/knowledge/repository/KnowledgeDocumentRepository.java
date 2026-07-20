package com.opspilot.knowledge.repository;

import com.opspilot.knowledge.entity.KnowledgeDocumentEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface KnowledgeDocumentRepository extends JpaRepository<KnowledgeDocumentEntity, Long> {

    Optional<KnowledgeDocumentEntity> findByContentHash(String contentHash);
}

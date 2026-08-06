package com.opspilot.knowledge.service.impl;

import com.opspilot.knowledge.dto.KnowledgeDocumentImportResult;
import com.opspilot.knowledge.entity.KnowledgeDocumentEntity;
import com.opspilot.knowledge.entity.KnowledgeDocumentVersionEntity;
import com.opspilot.knowledge.exception.InvalidKnowledgeDocumentException;
import com.opspilot.knowledge.repository.KnowledgeDocumentRepository;
import com.opspilot.knowledge.repository.KnowledgeDocumentVersionRepository;
import com.opspilot.knowledge.service.KnowledgeDocumentService;
import com.opspilot.knowledge.support.DocumentParser;
import com.opspilot.knowledge.support.KnowledgeChunker;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/** 文档导入编排：校验、内容去重、解析、落完整文档、切块并向量化。 */
@Service
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
public class KnowledgeDocumentServiceImpl implements KnowledgeDocumentService {

    static final long MAX_FILE_SIZE = 10L * 1024 * 1024;
    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of("md", "markdown", "pdf");

    private final KnowledgeDocumentRepository repository;
    private final KnowledgeDocumentVersionRepository versionRepository;
    private final DocumentParser parser;
    private final KnowledgeChunker chunker;
    private final VectorStore vectorStore;

    public KnowledgeDocumentServiceImpl(
        KnowledgeDocumentRepository repository,
        KnowledgeDocumentVersionRepository versionRepository,
        DocumentParser parser,
        KnowledgeChunker chunker,
        VectorStore vectorStore
    ) {
        this.repository = repository;
        this.versionRepository = versionRepository;
        this.parser = parser;
        this.chunker = chunker;
        this.vectorStore = vectorStore;
    }

    /**
     * 当前桥接阶段保留 PgVectorStore 与 MyBatis-Plus 同事务，先确保公共内核的版本/引用语义落地。
     * 下一阶段再把 Embedding 和 VectorStore 写入迁出该事务，替换为可恢复的索引任务。
     */
    @Override
    @Transactional
    public KnowledgeDocumentImportResult importDocument(MultipartFile file) {
        String filename = validateAndNormalizeFilename(file);
        byte[] bytes = readBytes(file);
        String contentHash = sha256(bytes);
        return repository.selectByContentHash(contentHash)
            .map(existing -> duplicateResult(existing, filename))
            .orElseGet(() -> importNew(filename, bytes, contentHash));
    }

    private KnowledgeDocumentImportResult importNew(String filename, byte[] bytes, String contentHash) {
        var parsed = parser.parse(filename, bytes);
        String sourceUri = "upload://" + contentHash + "/" + filename;
        KnowledgeDocumentEntity document = KnowledgeDocumentEntity.create(
            sourceUri,
            contentHash,
            parsed.title(),
            parsed.content()
        );
        // INSERT 返回后数据库自增主键已回填，版本与 Chunk 的稳定身份才能从逻辑文档派生。
        repository.insert(document);
        KnowledgeDocumentVersionEntity version = KnowledgeDocumentVersionEntity.received(
            document.id(), contentHash, parsed.title(), parsed.content(), sourceUri
        );
        versionRepository.insert(version);
        version.startIndexing();
        versionRepository.updateById(version);
        List<Document> chunks = chunker.chunk(
            document.id(), version.id(), parsed.title(), parsed.source(), parsed.content()
        );
        vectorStore.add(chunks);
        version.markVectorReady();
        versionRepository.updateById(version);
        document.publish(version.id());
        repository.updateById(document);
        return new KnowledgeDocumentImportResult(
            document.id(), parsed.title(), parsed.source(), chunks.size(), false, version.id(), version.status()
        );
    }

    private KnowledgeDocumentImportResult duplicateResult(KnowledgeDocumentEntity existing, String requestedSource) {
        return new KnowledgeDocumentImportResult(
            existing.id(), existing.title(), requestedSource, 0, true, existing.currentVersionId(), null
        );
    }

    private String validateAndNormalizeFilename(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new InvalidKnowledgeDocumentException("上传文档不能为空");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new InvalidKnowledgeDocumentException("单个知识文档不能超过 10MB");
        }
        String original = file.getOriginalFilename();
        if (original == null || original.isBlank()) {
            throw new InvalidKnowledgeDocumentException("上传文档必须包含文件名");
        }
        String normalizedPath = original.replace('\\', '/');
        String filename = normalizedPath.substring(normalizedPath.lastIndexOf('/') + 1);
        int dot = filename.lastIndexOf('.');
        String extension = dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!SUPPORTED_EXTENSIONS.contains(extension)) {
            throw new InvalidKnowledgeDocumentException("只支持 Markdown 或 PDF 文档");
        }
        return filename;
    }

    private byte[] readBytes(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException exception) {
            throw new InvalidKnowledgeDocumentException("读取上传文档失败", exception);
        }
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JVM 不支持 SHA-256", exception);
        }
    }
}

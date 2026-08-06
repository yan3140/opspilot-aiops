package com.opspilot.knowledge.service.impl;

import com.opspilot.knowledge.dto.KnowledgeDocumentImportResult;
import com.opspilot.knowledge.entity.KnowledgeDocumentEntity;
import com.opspilot.knowledge.entity.KnowledgeDocumentVersionEntity;
import com.opspilot.knowledge.entity.KnowledgeIndexTaskEntity;
import com.opspilot.knowledge.exception.InvalidKnowledgeDocumentException;
import com.opspilot.knowledge.repository.KnowledgeDocumentRepository;
import com.opspilot.knowledge.repository.KnowledgeDocumentVersionRepository;
import com.opspilot.knowledge.repository.KnowledgeIndexTaskRepository;
import com.opspilot.knowledge.service.KnowledgeDocumentService;
import com.opspilot.knowledge.support.DocumentParser;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/** 文档导入编排：事务内保存不可变版本与索引任务，embedding 由后台 worker 异步执行。 */
@Service
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
public class KnowledgeDocumentServiceImpl implements KnowledgeDocumentService {

    static final long MAX_FILE_SIZE = 10L * 1024 * 1024;
    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of("md", "markdown", "pdf");

    private final KnowledgeDocumentRepository repository;
    private final KnowledgeDocumentVersionRepository versionRepository;
    private final KnowledgeIndexTaskRepository taskRepository;
    private final DocumentParser parser;

    public KnowledgeDocumentServiceImpl(
        KnowledgeDocumentRepository repository,
        KnowledgeDocumentVersionRepository versionRepository,
        KnowledgeIndexTaskRepository taskRepository,
        DocumentParser parser
    ) {
        this.repository = repository;
        this.versionRepository = versionRepository;
        this.taskRepository = taskRepository;
        this.parser = parser;
    }

    /**
     * 上传事务绝不跨越 embedding 网络调用。版本和任务同时提交后，即使进程重启也能恢复索引。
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
        KnowledgeIndexTaskEntity task = KnowledgeIndexTaskEntity.index(document.id(), version.id());
        taskRepository.insert(task);
        return new KnowledgeDocumentImportResult(
            document.id(), parsed.title(), parsed.source(), null, false, version.id(), version.status(), task.id()
        );
    }

    private KnowledgeDocumentImportResult duplicateResult(KnowledgeDocumentEntity existing, String requestedSource) {
        return new KnowledgeDocumentImportResult(
            existing.id(), existing.title(), requestedSource, 0, true, existing.currentVersionId(), null, null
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

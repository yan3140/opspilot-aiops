package com.opspilot.knowledge.service.impl;

import com.opspilot.knowledge.entity.KnowledgeDocumentEntity;
import com.opspilot.knowledge.entity.KnowledgeDocumentVersionEntity;
import com.opspilot.knowledge.entity.KnowledgeIndexTaskEntity;
import com.opspilot.knowledge.repository.KnowledgeDocumentRepository;
import com.opspilot.knowledge.repository.KnowledgeDocumentVersionRepository;
import com.opspilot.knowledge.repository.KnowledgeIndexTaskRepository;
import com.opspilot.knowledge.service.KnowledgeIndexTaskService;
import java.util.List;
import java.util.UUID;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 索引任务的数据库状态收敛点。向量调用在本类外执行，避免事务占用连接等待 embedding 服务。
 */
@Service
public class KnowledgeIndexTaskStateService implements KnowledgeIndexTaskService {

    private final KnowledgeIndexTaskRepository taskRepository;
    private final KnowledgeDocumentRepository documentRepository;
    private final KnowledgeDocumentVersionRepository versionRepository;
    private final JdbcTemplate jdbcTemplate;

    public KnowledgeIndexTaskStateService(
        KnowledgeIndexTaskRepository taskRepository,
        KnowledgeDocumentRepository documentRepository,
        KnowledgeDocumentVersionRepository versionRepository,
        JdbcTemplate jdbcTemplate
    ) {
        this.taskRepository = taskRepository;
        this.documentRepository = documentRepository;
        this.versionRepository = versionRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public List<KnowledgeIndexTaskEntity> claimAvailable(String workerId, int limit) {
        List<KnowledgeIndexTaskEntity> tasks = taskRepository.claimAvailable(limit);
        Instant now = databaseNow();
        for (KnowledgeIndexTaskEntity task : tasks) {
            KnowledgeDocumentVersionEntity version = versionRepository.selectById(task.documentVersionId());
            if (version == null) {
                task.recordFailure("索引任务引用的文档版本不存在");
            } else {
                version.startIndexing();
                versionRepository.updateById(version);
                task.claim(workerId, now);
            }
            taskRepository.updateById(task);
        }
        return tasks;
    }

    /** 向量已成功写入后，在一个事务内更新版本、发布指针与任务终态。 */
    @Transactional
    public void complete(UUID taskId) {
        KnowledgeIndexTaskEntity task = requireTask(taskId);
        KnowledgeDocumentVersionEntity version = requireVersion(task.documentVersionId());
        KnowledgeDocumentEntity document = requireDocument(task.documentId());
        version.markVectorReady();
        versionRepository.updateById(version);
        if (shouldPublish(document, version)) {
            document.publish(version.id());
            documentRepository.updateById(document);
        }
        task.markSucceeded(databaseNow());
        taskRepository.updateById(task);
    }

    /** 关键词索引是 PostgreSQL 维护的 pg_trgm 索引，确认版本字段已落库后即可独立标记 READY。 */
    @Transactional
    public void markKeywordReady(UUID taskId) {
        KnowledgeIndexTaskEntity task = requireTask(taskId);
        KnowledgeDocumentVersionEntity version = requireVersion(task.documentVersionId());
        version.markKeywordReady();
        versionRepository.updateById(version);
    }

    @Transactional
    public void fail(UUID taskId, String error) {
        KnowledgeIndexTaskEntity task = requireTask(taskId);
        boolean exhausted = task.recordFailure(error, databaseNow());
        if (exhausted) {
            KnowledgeDocumentVersionEntity version = requireVersion(task.documentVersionId());
            version.markVectorFailed();
            versionRepository.updateById(version);
            if (version.status().isUsable()) {
                KnowledgeDocumentEntity document = requireDocument(task.documentId());
                if (shouldPublish(document, version)) {
                    document.publish(version.id());
                    documentRepository.updateById(document);
                }
            }
        }
        taskRepository.updateById(task);
    }

    @Override
    @Transactional
    public void replay(UUID taskId) {
        KnowledgeIndexTaskEntity task = requireTask(taskId);
        KnowledgeDocumentVersionEntity version = requireVersion(task.documentVersionId());
        version.retryVectorIndex();
        versionRepository.updateById(version);
        task.replay(databaseNow());
        taskRepository.updateById(task);
    }

    private KnowledgeIndexTaskEntity requireTask(UUID id) {
        KnowledgeIndexTaskEntity task = taskRepository.selectById(id);
        if (task == null) {
            throw new IllegalArgumentException("知识索引任务不存在: " + id);
        }
        return task;
    }

    private KnowledgeDocumentVersionEntity requireVersion(UUID id) {
        KnowledgeDocumentVersionEntity version = versionRepository.selectById(id);
        if (version == null) {
            throw new IllegalStateException("知识文档版本不存在: " + id);
        }
        return version;
    }

    private KnowledgeDocumentEntity requireDocument(Long id) {
        KnowledgeDocumentEntity document = documentRepository.selectById(id);
        if (document == null) {
            throw new IllegalStateException("知识文档不存在: " + id);
        }
        return document;
    }

    /**
     * worker 可以乱序完成，较旧版本不得把已经发布的新版本回退。当前指针异常缺失时也不贸然覆盖，
     * 留给人工排查而不是把不一致状态悄悄扩大。
     */
    private boolean shouldPublish(KnowledgeDocumentEntity document, KnowledgeDocumentVersionEntity candidate) {
        if (document.currentVersionId() == null || document.currentVersionId().equals(candidate.id())) {
            return true;
        }
        KnowledgeDocumentVersionEntity current = versionRepository.selectById(document.currentVersionId());
        return current != null && current.versionNo() <= candidate.versionNo();
    }

    /** 索引表的到期条件由 PostgreSQL 判断，写入同一时钟基准可避免节点时间漂移破坏重试语义。 */
    private Instant databaseNow() {
        Timestamp timestamp = jdbcTemplate.queryForObject("SELECT CURRENT_TIMESTAMP", Timestamp.class);
        if (timestamp == null) {
            throw new IllegalStateException("无法读取知识索引任务的数据库时间");
        }
        return timestamp.toInstant();
    }
}

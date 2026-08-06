package com.opspilot.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.opspilot.knowledge.core.domain.IndexOperation;
import com.opspilot.knowledge.dto.KnowledgeIndexTaskStatus;
import com.opspilot.shared.persistence.UuidTypeHandler;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * 关系库中的索引 Outbox。taskKey 是幂等键；租约而非长事务保护多实例 worker 并发领取。
 */
@TableName(value = "knowledge_index_task", autoResultMap = true)
public class KnowledgeIndexTaskEntity {

    private static final int MAX_ATTEMPTS = 3;
    private static final Duration LEASE_DURATION = Duration.ofMinutes(2);

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String taskKey;
    private Long documentId;

    @TableField(typeHandler = UuidTypeHandler.class)
    private UUID documentVersionId;

    private IndexOperation operation;
    private KnowledgeIndexTaskStatus status;
    private int attemptCount;
    private int maxAttempts;
    private Instant nextAttemptAt;
    private String leaseOwner;
    private Instant leaseExpiresAt;
    private String lastError;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant completedAt;

    protected KnowledgeIndexTaskEntity() {
    }

    public static KnowledgeIndexTaskEntity index(Long documentId, UUID documentVersionId) {
        var task = new KnowledgeIndexTaskEntity();
        task.id = UUID.randomUUID();
        task.documentId = documentId;
        task.documentVersionId = documentVersionId;
        task.taskKey = "KNOWLEDGE_INDEX:" + documentId + ":" + documentVersionId;
        task.operation = IndexOperation.INDEX;
        task.status = KnowledgeIndexTaskStatus.PENDING;
        task.maxAttempts = MAX_ATTEMPTS;
        task.nextAttemptAt = Instant.now();
        task.createdAt = task.nextAttemptAt;
        task.updatedAt = task.nextAttemptAt;
        return task;
    }

    public UUID id() { return id; }
    public Long documentId() { return documentId; }
    public UUID documentVersionId() { return documentVersionId; }
    public KnowledgeIndexTaskStatus status() { return status; }

    /** 领取时才增加尝试次数；进程崩溃后过期租约会被下一轮重新领取。 */
    public void claim(String workerId) {
        claim(workerId, Instant.now());
    }

    /** 调度时间由 StateService 提供数据库时钟，避免多机时钟偏差延长租约。 */
    public void claim(String workerId, Instant now) {
        status = KnowledgeIndexTaskStatus.RUNNING;
        attemptCount++;
        leaseOwner = workerId;
        leaseExpiresAt = now.plus(LEASE_DURATION);
        updatedAt = now;
    }

    public void markSucceeded() {
        markSucceeded(Instant.now());
    }

    public void markSucceeded(Instant now) {
        status = KnowledgeIndexTaskStatus.SUCCEEDED;
        leaseOwner = null;
        leaseExpiresAt = null;
        completedAt = Instant.now();
        updatedAt = completedAt;
    }

    /** 返回 true 表示已经耗尽重试次数，应同步把版本收敛为 FAILED。 */
    public boolean recordFailure(String error) {
        return recordFailure(error, Instant.now());
    }

    public boolean recordFailure(String error, Instant now) {
        lastError = error;
        leaseOwner = null;
        leaseExpiresAt = null;
        updatedAt = now;
        if (attemptCount >= maxAttempts) {
            status = KnowledgeIndexTaskStatus.DEAD_LETTER;
            completedAt = now;
            return true;
        }
        status = KnowledgeIndexTaskStatus.RETRY_WAIT;
        nextAttemptAt = now.plusSeconds(1L << Math.min(attemptCount, 5));
        return false;
    }

    public void replay() {
        replay(Instant.now());
    }

    public void replay(Instant now) {
        if (status != KnowledgeIndexTaskStatus.DEAD_LETTER) {
            throw new IllegalStateException("只有死信知识索引任务可以重放");
        }
        status = KnowledgeIndexTaskStatus.PENDING;
        attemptCount = 0;
        nextAttemptAt = now;
        leaseOwner = null;
        leaseExpiresAt = null;
        lastError = null;
        completedAt = null;
        updatedAt = now;
    }
}

CREATE TABLE knowledge_index_task (
    id UUID PRIMARY KEY,
    task_key VARCHAR(256) NOT NULL UNIQUE,
    document_id BIGINT NOT NULL REFERENCES knowledge_document(id) ON DELETE CASCADE,
    document_version_id UUID NOT NULL REFERENCES knowledge_document_version(id) ON DELETE CASCADE,
    operation VARCHAR(32) NOT NULL CHECK (operation IN ('INDEX', 'DELETE')),
    status VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'RETRY_WAIT', 'DEAD_LETTER', 'SUCCEEDED')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    max_attempts INTEGER NOT NULL CHECK (max_attempts > 0),
    next_attempt_at TIMESTAMPTZ NOT NULL,
    lease_owner VARCHAR(128),
    lease_expires_at TIMESTAMPTZ,
    last_error TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ
);

CREATE INDEX idx_knowledge_index_task_claim
    ON knowledge_index_task (next_attempt_at, created_at)
    WHERE status IN ('PENDING', 'RETRY_WAIT');

CREATE INDEX idx_knowledge_index_task_lease
    ON knowledge_index_task (lease_expires_at)
    WHERE status = 'RUNNING';

COMMENT ON TABLE knowledge_index_task IS '知识文档索引 Outbox；以任务键去重、以租约支持多实例恢复';
COMMENT ON COLUMN knowledge_index_task.task_key IS 'KNOWLEDGE_INDEX:{documentId}:{versionId} 幂等键';
COMMENT ON COLUMN knowledge_index_task.status IS '索引任务状态，DEAD_LETTER 需要人工重放';
COMMENT ON COLUMN knowledge_index_task.lease_expires_at IS 'worker 崩溃后的可重新领取时刻';

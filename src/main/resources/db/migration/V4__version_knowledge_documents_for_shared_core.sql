-- 共享内核以不可变文档版本为检索事实；逻辑文档只保存当前已发布版本指针。
ALTER TABLE knowledge_document
    ADD COLUMN source_type VARCHAR(32) NOT NULL DEFAULT 'UPLOAD',
    ADD COLUMN current_version_id UUID,
    ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;

CREATE TABLE knowledge_document_version (
    id UUID PRIMARY KEY,
    document_id BIGINT NOT NULL REFERENCES knowledge_document(id) ON DELETE CASCADE,
    version_no INTEGER NOT NULL CHECK (version_no > 0),
    content_hash VARCHAR(64) NOT NULL,
    title TEXT NOT NULL,
    content TEXT NOT NULL,
    source_uri TEXT NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN (
        'RECEIVED', 'INDEXING', 'READY', 'PARTIAL_READY', 'FAILED', 'DELETED'
    )),
    keyword_enabled BOOLEAN NOT NULL,
    vector_enabled BOOLEAN NOT NULL,
    keyword_availability VARCHAR(32) NOT NULL CHECK (keyword_availability IN (
        'NOT_REQUIRED', 'PENDING', 'READY', 'FAILED'
    )),
    vector_availability VARCHAR(32) NOT NULL CHECK (vector_availability IN (
        'NOT_REQUIRED', 'PENDING', 'READY', 'FAILED'
    )),
    embedding_provider VARCHAR(128) NOT NULL,
    embedding_model VARCHAR(256) NOT NULL,
    embedding_dimensions INTEGER NOT NULL CHECK (embedding_dimensions >= 0),
    chunking_policy_version VARCHAR(128) NOT NULL,
    keyword_schema_version VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (document_id, version_no),
    UNIQUE (document_id, content_hash)
);

ALTER TABLE knowledge_document
    ADD CONSTRAINT fk_knowledge_document_current_version
    FOREIGN KEY (current_version_id) REFERENCES knowledge_document_version(id);

-- Spring AI 支持 TEXT 主键，因此直接保存公共内核约定的 document:version:chunk 稳定标识。
ALTER TABLE knowledge_chunk
    ALTER COLUMN id TYPE TEXT USING id::TEXT,
    ADD COLUMN document_version_id UUID
        GENERATED ALWAYS AS (NULLIF(metadata ->> 'documentVersionId', '')::UUID) STORED;

ALTER TABLE knowledge_chunk
    DROP CONSTRAINT uq_knowledge_chunk_document_index,
    ADD CONSTRAINT uq_knowledge_chunk_document_version_index
        UNIQUE (document_id, document_version_id, chunk_index);

CREATE INDEX idx_knowledge_document_version_document_status
    ON knowledge_document_version (document_id, status, version_no DESC);

COMMENT ON COLUMN knowledge_document.source_type IS '逻辑文档来源类型，例如 UPLOAD 或 RUNBOOK';
COMMENT ON COLUMN knowledge_document.current_version_id IS '当前已发布且可供检索的不可变版本';
COMMENT ON COLUMN knowledge_document.updated_at IS '逻辑文档最近一次版本或发布指针更新时刻';
COMMENT ON TABLE knowledge_document_version IS '知识文档不可变版本及其索引配置快照';
COMMENT ON COLUMN knowledge_document_version.status IS '共享内核文档版本状态';
COMMENT ON COLUMN knowledge_document_version.keyword_availability IS '本版本关键词索引可用状态';
COMMENT ON COLUMN knowledge_document_version.vector_availability IS '本版本向量索引可用状态';
COMMENT ON COLUMN knowledge_chunk.document_version_id IS '从引用 metadata 生成的知识文档版本标识';

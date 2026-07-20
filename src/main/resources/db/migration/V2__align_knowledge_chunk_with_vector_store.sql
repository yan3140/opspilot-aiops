-- Task 8 前 knowledge_chunk 尚无写入路径；若某环境已有数据则主动中止，避免静默丢失。
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM knowledge_chunk LIMIT 1) THEN
        RAISE EXCEPTION 'knowledge_chunk contains data; migrate it before applying V2';
    END IF;
END
$$;

DROP TABLE knowledge_chunk;

CREATE TABLE knowledge_chunk (
    id UUID PRIMARY KEY,
    content TEXT NOT NULL,
    metadata JSONB NOT NULL,
    embedding vector(1536) NOT NULL,
    document_id BIGINT GENERATED ALWAYS AS ((metadata ->> 'documentId')::BIGINT) STORED,
    section TEXT GENERATED ALWAYS AS (metadata ->> 'section') STORED,
    chunk_index INTEGER GENERATED ALWAYS AS ((metadata ->> 'chunkIndex')::INTEGER) STORED,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_knowledge_chunk_document
        FOREIGN KEY (document_id) REFERENCES knowledge_document(id) ON DELETE CASCADE,
    CONSTRAINT uq_knowledge_chunk_document_index UNIQUE (document_id, chunk_index),
    CONSTRAINT ck_knowledge_chunk_metadata CHECK (
        metadata ?& ARRAY['documentId', 'title', 'source', 'section', 'chunkIndex']
        AND chunk_index >= 0
    )
);

COMMENT ON TABLE knowledge_chunk IS '知识库文档分块与向量检索单元';
COMMENT ON COLUMN knowledge_chunk.id IS 'Spring AI 文档 UUID，由文档主键和分块序号稳定生成';
COMMENT ON COLUMN knowledge_chunk.content IS '包含章节标题的分块正文，用于嵌入和引用';
COMMENT ON COLUMN knowledge_chunk.metadata IS '引用元数据，包含文档、标题、来源、章节和分块序号';
COMMENT ON COLUMN knowledge_chunk.embedding IS '分块正文的 1536 维向量表示';
COMMENT ON COLUMN knowledge_chunk.document_id IS '从 metadata 生成的完整知识文档外键';
COMMENT ON COLUMN knowledge_chunk.section IS '从 metadata 生成的章节标题';
COMMENT ON COLUMN knowledge_chunk.chunk_index IS '从 metadata 生成的文档内分块序号';
COMMENT ON COLUMN knowledge_chunk.created_at IS '知识分块创建时间';

CREATE INDEX idx_knowledge_chunk_embedding_cosine
    ON knowledge_chunk USING hnsw (embedding vector_cosine_ops);

CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- 中文全文检索不依赖 PostgreSQL 默认 tsvector 配置；pg_trgm 同时覆盖错误码、类名、配置键和子串匹配。
CREATE INDEX idx_knowledge_chunk_content_trgm
    ON knowledge_chunk USING GIN (content gin_trgm_ops);

CREATE INDEX idx_knowledge_chunk_title_trgm
    ON knowledge_chunk USING GIN ((metadata ->> 'title') gin_trgm_ops);

CREATE INDEX idx_knowledge_chunk_source_trgm
    ON knowledge_chunk USING GIN ((metadata ->> 'source') gin_trgm_ops);

COMMENT ON INDEX idx_knowledge_chunk_content_trgm IS '知识分块内容的 pg_trgm 关键词和精确检索索引';
COMMENT ON INDEX idx_knowledge_chunk_title_trgm IS '知识分块标题的 pg_trgm 关键词检索索引';
COMMENT ON INDEX idx_knowledge_chunk_source_trgm IS '知识分块来源的 pg_trgm 关键词检索索引';

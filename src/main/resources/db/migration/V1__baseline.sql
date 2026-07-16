CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE alert (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    fingerprint VARCHAR(64) NOT NULL UNIQUE,
    service VARCHAR(128) NOT NULL,
    environment VARCHAR(64) NOT NULL,
    rule_name VARCHAR(256) NOT NULL,
    labels JSONB NOT NULL DEFAULT '{}'::jsonb,
    occurrence_count BIGINT NOT NULL DEFAULT 1 CHECK (occurrence_count > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE alert IS '告警聚合记录，同一稳定指纹只保留一条';
COMMENT ON COLUMN alert.id IS '告警技术主键';
COMMENT ON COLUMN alert.fingerprint IS '告警唯一指纹，SHA-256 小写十六进制';
COMMENT ON COLUMN alert.service IS '发生告警的服务名称';
COMMENT ON COLUMN alert.environment IS '告警所在环境，例如 prod 或 staging';
COMMENT ON COLUMN alert.rule_name IS '告警规则名称';
COMMENT ON COLUMN alert.labels IS '告警原始标签快照';
COMMENT ON COLUMN alert.occurrence_count IS '该指纹已接收的告警次数';
COMMENT ON COLUMN alert.created_at IS '首次接收该告警的时间';
COMMENT ON COLUMN alert.last_seen_at IS '最近一次接收该告警的时间';

CREATE INDEX idx_alert_service_environment_last_seen
    ON alert (service, environment, last_seen_at DESC);

CREATE TABLE alert_occurrence (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    alert_id BIGINT NOT NULL REFERENCES alert(id),
    observed_at TIMESTAMPTZ NOT NULL,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE alert_occurrence IS '告警每次观测的审计记录';
COMMENT ON COLUMN alert_occurrence.id IS '告警观测技术主键';
COMMENT ON COLUMN alert_occurrence.alert_id IS '所属告警聚合记录';
COMMENT ON COLUMN alert_occurrence.observed_at IS '上游观测到告警的时间';
COMMENT ON COLUMN alert_occurrence.payload IS '上游告警原始载荷快照';
COMMENT ON COLUMN alert_occurrence.created_at IS '观测记录写入时间';

CREATE INDEX idx_alert_occurrence_alert_observed
    ON alert_occurrence (alert_id, observed_at DESC);

CREATE TABLE outbox_event (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    aggregate_type VARCHAR(128) NOT NULL,
    aggregate_id BIGINT NOT NULL,
    event_type VARCHAR(128) NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ
);

COMMENT ON TABLE outbox_event IS '与业务事务一起提交、等待投递到 Kafka 的事件';
COMMENT ON COLUMN outbox_event.id IS 'Outbox 技术主键';
COMMENT ON COLUMN outbox_event.event_id IS '跨消息链路唯一事件标识';
COMMENT ON COLUMN outbox_event.aggregate_type IS '事件所属聚合类型';
COMMENT ON COLUMN outbox_event.aggregate_id IS '事件所属聚合技术主键';
COMMENT ON COLUMN outbox_event.event_type IS '事件类型与版本标识';
COMMENT ON COLUMN outbox_event.payload IS '待投递事件载荷';
COMMENT ON COLUMN outbox_event.created_at IS '事件写入 Outbox 的时间';
COMMENT ON COLUMN outbox_event.published_at IS '成功投递到 Kafka 的时间，空值表示待投递';

CREATE INDEX idx_outbox_event_unpublished
    ON outbox_event (created_at)
    WHERE published_at IS NULL;

CREATE TABLE diagnosis_task (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    alert_id BIGINT NOT NULL UNIQUE REFERENCES alert(id),
    source_event_id UUID NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL CHECK (
        status IN (
            'PENDING', 'COLLECTING_EVIDENCE', 'RETRIEVING_KNOWLEDGE', 'REASONING',
            'SUCCEEDED', 'DEGRADED', 'FAILED'
        )
    ),
    failure_reason TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE diagnosis_task IS '由告警事件创建并按状态机推进的诊断任务';
COMMENT ON COLUMN diagnosis_task.id IS '诊断任务技术主键';
COMMENT ON COLUMN diagnosis_task.alert_id IS '触发诊断的告警聚合记录，每条告警只创建一个任务';
COMMENT ON COLUMN diagnosis_task.source_event_id IS '创建任务的 Kafka 事件唯一标识，用于幂等消费';
COMMENT ON COLUMN diagnosis_task.status IS '诊断状态机当前状态';
COMMENT ON COLUMN diagnosis_task.failure_reason IS '失败或降级的原因说明';
COMMENT ON COLUMN diagnosis_task.created_at IS '诊断任务创建时间';
COMMENT ON COLUMN diagnosis_task.started_at IS '首次开始执行诊断的时间';
COMMENT ON COLUMN diagnosis_task.completed_at IS '进入终态的时间';
COMMENT ON COLUMN diagnosis_task.updated_at IS '诊断任务最近状态变更时间';

CREATE INDEX idx_diagnosis_task_status_updated
    ON diagnosis_task (status, updated_at DESC);

CREATE TABLE diagnosis_evidence (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    diagnosis_task_id BIGINT NOT NULL REFERENCES diagnosis_task(id),
    sequence_number BIGINT NOT NULL CHECK (sequence_number > 0),
    source_type VARCHAR(64) NOT NULL,
    source_reference TEXT NOT NULL,
    content TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (diagnosis_task_id, sequence_number)
);

COMMENT ON TABLE diagnosis_evidence IS '诊断过程中采集的可追溯证据';
COMMENT ON COLUMN diagnosis_evidence.id IS '证据技术主键';
COMMENT ON COLUMN diagnosis_evidence.diagnosis_task_id IS '所属诊断任务';
COMMENT ON COLUMN diagnosis_evidence.sequence_number IS '任务内证据采集顺序';
COMMENT ON COLUMN diagnosis_evidence.source_type IS '证据来源类型，例如 PROMETHEUS、LOKI 或 KNOWLEDGE_BASE';
COMMENT ON COLUMN diagnosis_evidence.source_reference IS '可回溯的查询、文档或日志来源标识';
COMMENT ON COLUMN diagnosis_evidence.content IS '归一化后的证据正文';
COMMENT ON COLUMN diagnosis_evidence.created_at IS '证据持久化时间';

CREATE TABLE diagnosis_result (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    diagnosis_task_id BIGINT NOT NULL UNIQUE REFERENCES diagnosis_task(id),
    summary TEXT NOT NULL,
    root_causes JSONB NOT NULL DEFAULT '[]'::jsonb,
    evidence_ids JSONB NOT NULL DEFAULT '[]'::jsonb,
    actions JSONB NOT NULL DEFAULT '[]'::jsonb,
    citations JSONB NOT NULL DEFAULT '[]'::jsonb,
    confidence NUMERIC(5, 4) CHECK (confidence BETWEEN 0 AND 1),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE diagnosis_result IS '诊断任务的结构化结论快照';
COMMENT ON COLUMN diagnosis_result.id IS '诊断结果技术主键';
COMMENT ON COLUMN diagnosis_result.diagnosis_task_id IS '所属诊断任务，每个任务最多一个最终结果';
COMMENT ON COLUMN diagnosis_result.summary IS '面向用户的诊断摘要';
COMMENT ON COLUMN diagnosis_result.root_causes IS '一至三个根因候选及其说明';
COMMENT ON COLUMN diagnosis_result.evidence_ids IS '支撑结论的证据标识列表';
COMMENT ON COLUMN diagnosis_result.actions IS '建议的人工处置步骤列表';
COMMENT ON COLUMN diagnosis_result.citations IS '知识库或外部证据的引用列表';
COMMENT ON COLUMN diagnosis_result.confidence IS '诊断置信度，取值范围为 0 到 1';
COMMENT ON COLUMN diagnosis_result.created_at IS '诊断结果生成时间';

CREATE TABLE progress_event (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    diagnosis_task_id BIGINT NOT NULL REFERENCES diagnosis_task(id),
    sequence_number BIGINT NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (diagnosis_task_id, sequence_number)
);

COMMENT ON TABLE progress_event IS '可供 SSE 断线续传的诊断进度事件';
COMMENT ON COLUMN progress_event.id IS '进度事件技术主键';
COMMENT ON COLUMN progress_event.diagnosis_task_id IS '所属诊断任务';
COMMENT ON COLUMN progress_event.sequence_number IS '任务内单调递增的事件序号';
COMMENT ON COLUMN progress_event.event_type IS '进度事件类型';
COMMENT ON COLUMN progress_event.payload IS '进度事件展示载荷';
COMMENT ON COLUMN progress_event.created_at IS '进度事件持久化时间';

CREATE TABLE knowledge_document (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source_uri TEXT NOT NULL UNIQUE,
    content_hash VARCHAR(64) NOT NULL UNIQUE,
    title TEXT NOT NULL,
    content TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE knowledge_document IS '导入的完整运行手册或历史故障文档';
COMMENT ON COLUMN knowledge_document.id IS '知识文档技术主键';
COMMENT ON COLUMN knowledge_document.source_uri IS '文档来源路径或逻辑标识';
COMMENT ON COLUMN knowledge_document.content_hash IS '文档内容 SHA-256，用于导入去重';
COMMENT ON COLUMN knowledge_document.title IS '文档标题';
COMMENT ON COLUMN knowledge_document.content IS '解析后的完整文档正文';
COMMENT ON COLUMN knowledge_document.created_at IS '文档导入时间';

CREATE TABLE knowledge_chunk (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    document_id BIGINT NOT NULL REFERENCES knowledge_document(id),
    section VARCHAR(512) NOT NULL,
    chunk_index INTEGER NOT NULL CHECK (chunk_index >= 0),
    content TEXT NOT NULL,
    embedding vector(1536) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (document_id, chunk_index)
);

COMMENT ON TABLE knowledge_chunk IS '知识库文档分块与向量检索单元';
COMMENT ON COLUMN knowledge_chunk.id IS '知识分块技术主键';
COMMENT ON COLUMN knowledge_chunk.document_id IS '所属完整知识文档';
COMMENT ON COLUMN knowledge_chunk.section IS '分块所在标题或章节';
COMMENT ON COLUMN knowledge_chunk.chunk_index IS '文档内从零开始的分块序号';
COMMENT ON COLUMN knowledge_chunk.content IS '用于检索与引用的分块正文';
COMMENT ON COLUMN knowledge_chunk.embedding IS '分块正文的 1536 维向量表示';
COMMENT ON COLUMN knowledge_chunk.created_at IS '知识分块创建时间';

CREATE INDEX idx_knowledge_chunk_embedding_cosine
    ON knowledge_chunk USING hnsw (embedding vector_cosine_ops);

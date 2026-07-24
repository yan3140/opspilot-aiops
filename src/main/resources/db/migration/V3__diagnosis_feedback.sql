CREATE TABLE diagnosis_feedback (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    diagnosis_task_id BIGINT NOT NULL REFERENCES diagnosis_task(id),
    session_id VARCHAR(128) NOT NULL,
    rating VARCHAR(32) NOT NULL CHECK (rating IN ('HELPFUL', 'NOT_HELPFUL')),
    comment TEXT CHECK (comment IS NULL OR char_length(comment) <= 500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (diagnosis_task_id, session_id)
);

COMMENT ON TABLE diagnosis_feedback IS '用户对诊断结果的反馈记录，用于后续评测集、Memory 和 Prompt 优化';
COMMENT ON COLUMN diagnosis_feedback.id IS '诊断反馈技术主键';
COMMENT ON COLUMN diagnosis_feedback.diagnosis_task_id IS '被反馈的诊断任务 ID';
COMMENT ON COLUMN diagnosis_feedback.session_id IS '前端会话标识，同一诊断同一会话重复提交时更新原记录';
COMMENT ON COLUMN diagnosis_feedback.rating IS '反馈类型：HELPFUL 表示有帮助，NOT_HELPFUL 表示无帮助';
COMMENT ON COLUMN diagnosis_feedback.comment IS '用户补充说明，最多 500 字';
COMMENT ON COLUMN diagnosis_feedback.created_at IS '反馈首次创建时间';
COMMENT ON COLUMN diagnosis_feedback.updated_at IS '反馈最后更新时间';

CREATE INDEX idx_diagnosis_feedback_task_updated
    ON diagnosis_feedback (diagnosis_task_id, updated_at DESC);

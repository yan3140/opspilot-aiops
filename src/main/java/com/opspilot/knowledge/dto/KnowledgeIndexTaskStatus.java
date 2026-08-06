package com.opspilot.knowledge.dto;

/** 索引任务的运行态；DEAD_LETTER 只能经人工重放回到 PENDING。 */
public enum KnowledgeIndexTaskStatus {
    PENDING,
    RUNNING,
    RETRY_WAIT,
    DEAD_LETTER,
    SUCCEEDED
}

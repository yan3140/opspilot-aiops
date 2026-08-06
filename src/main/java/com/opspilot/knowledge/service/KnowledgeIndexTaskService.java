package com.opspilot.knowledge.service;

import java.util.UUID;

/** 供后续管理接口调用的索引任务服务；当前先暴露死信重放能力。 */
public interface KnowledgeIndexTaskService {

    void replay(UUID taskId);
}

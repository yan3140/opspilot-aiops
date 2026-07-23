package com.opspilot.diagnosis.service;

/** Agent 模型客户端，只暴露一次窄 Prompt 调用，业务阶段由编排器控制。 */
public interface AgentDiagnosisClient {

    String complete(String instructions, String input);
}

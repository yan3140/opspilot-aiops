package com.opspilot.diagnosis.service.impl;

import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.diagnosis.dto.AgentDiagnosisOutput;
import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import com.opspilot.diagnosis.service.DiagnosisOrchestrator;
import com.opspilot.diagnosis.support.DiagnosisAgentGraphWorkflow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * MVC serviceImpl 层的诊断入口。
 *
 * <p>这里故意只保留事务边界和用例入口，不再手写一长串 Agent 步骤；
 * 具体编排交给 Spring AI Alibaba Graph 工作流，避免 serviceImpl 既像应用服务又像流程引擎。</p>
 */
@Service
public class DiagnosisOrchestratorImpl implements DiagnosisOrchestrator {

    private final DiagnosisAgentGraphWorkflow graphWorkflow;

    public DiagnosisOrchestratorImpl(DiagnosisAgentGraphWorkflow graphWorkflow) {
        this.graphWorkflow = graphWorkflow;
    }

    /** 诊断任务、证据、结果必须在同一事务内推进，防止任务成功但证据/结果丢失。 */
    @Override
    @Transactional
    public AgentDiagnosisOutput diagnose(DiagnosisTaskEntity task, AlertEntity alert) {
        return graphWorkflow.run(task, alert);
    }
}

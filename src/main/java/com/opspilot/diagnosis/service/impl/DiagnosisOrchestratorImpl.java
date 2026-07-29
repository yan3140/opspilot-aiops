package com.opspilot.diagnosis.service.impl;

import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.diagnosis.dto.AgentDiagnosisOutput;
import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import com.opspilot.diagnosis.service.DiagnosisOrchestrator;
import com.opspilot.diagnosis.support.DiagnosisAgentGraphWorkflow;
import com.opspilot.observability.support.OpsPilotMetrics;
import org.slf4j.MDC;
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
    private final OpsPilotMetrics metrics;

    public DiagnosisOrchestratorImpl(DiagnosisAgentGraphWorkflow graphWorkflow, OpsPilotMetrics metrics) {
        this.graphWorkflow = graphWorkflow;
        this.metrics = metrics;
    }

    /** 诊断任务、证据、结果必须在同一事务内推进，防止任务成功但证据/结果丢失。 */
    @Override
    @Transactional
    public AgentDiagnosisOutput diagnose(DiagnosisTaskEntity task, AlertEntity alert) {
        try (
            MDC.MDCCloseable alertId = MDC.putCloseable("alertId", String.valueOf(alert.id()));
            MDC.MDCCloseable diagnosisId = MDC.putCloseable("diagnosisId", String.valueOf(task.id()))
        ) {
            return metrics.recordDiagnosis(task::status, () -> graphWorkflow.run(task, alert));
        }
    }
}

package com.opspilot.diagnosis.service;

import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.diagnosis.dto.AgentDiagnosisOutput;
import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;

/** 诊断编排入口；无 HTTP controller，由 Kafka 消费或后续调度器调用。 */
public interface DiagnosisOrchestrator {

    AgentDiagnosisOutput diagnose(DiagnosisTaskEntity task, AlertEntity alert);
}

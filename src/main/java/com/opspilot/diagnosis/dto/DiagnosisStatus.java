package com.opspilot.diagnosis.dto;

/** 诊断任务的持久化状态；终态为 SUCCEEDED、DEGRADED、FAILED。 */
public enum DiagnosisStatus {
    PENDING,
    COLLECTING_EVIDENCE,
    RETRIEVING_KNOWLEDGE,
    REASONING,
    SUCCEEDED,
    DEGRADED,
    FAILED
}

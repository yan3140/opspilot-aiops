package com.opspilot.diagnosis.service;

import com.opspilot.diagnosis.dto.DiagnosisFeedbackRequest;
import com.opspilot.diagnosis.entity.DiagnosisFeedbackEntity;

/** 诊断反馈服务；同一 session 的重复提交必须更新旧反馈，而不是插入多条噪声数据。 */
public interface DiagnosisFeedbackService {

    DiagnosisFeedbackEntity save(Long diagnosisTaskId, DiagnosisFeedbackRequest request);
}

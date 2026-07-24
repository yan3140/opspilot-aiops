package com.opspilot.diagnosis.service;

import com.opspilot.diagnosis.dto.DiagnosisDetailResponse;

/** 诊断查询服务；为工作台/详情页提供脱敏后的诊断视图。 */
public interface DiagnosisQueryService {

    DiagnosisDetailResponse detail(Long diagnosisTaskId);
}

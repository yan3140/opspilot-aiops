package com.opspilot.diagnosis.controller;

import com.opspilot.diagnosis.dto.DiagnosisDetailResponse;
import com.opspilot.diagnosis.service.DiagnosisQueryService;
import com.opspilot.shared.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 诊断详情查询 HTTP 入口；Controller 不直接访问 Repository，保持 MVC 分层清晰。 */
@RestController
@RequestMapping("/api/v1/diagnoses")
public class DiagnosisQueryController {

    private final DiagnosisQueryService diagnosisQueryService;

    public DiagnosisQueryController(DiagnosisQueryService diagnosisQueryService) {
        this.diagnosisQueryService = diagnosisQueryService;
    }

    @GetMapping("/{diagnosisId}")
    public ApiResponse<DiagnosisDetailResponse> detail(@PathVariable Long diagnosisId) {
        return ApiResponse.success("诊断详情已返回", diagnosisQueryService.detail(diagnosisId));
    }
}

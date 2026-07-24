package com.opspilot.diagnosis.controller;

import com.opspilot.diagnosis.dto.DiagnosisFeedbackRequest;
import com.opspilot.diagnosis.service.DiagnosisFeedbackService;
import com.opspilot.shared.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 诊断反馈 HTTP 入口；反馈是后续评测集、memory 和 prompt 优化的重要监督信号。 */
@RestController
@RequestMapping("/api/v1/diagnoses")
public class DiagnosisFeedbackController {

    private final DiagnosisFeedbackService feedbackService;

    public DiagnosisFeedbackController(DiagnosisFeedbackService feedbackService) {
        this.feedbackService = feedbackService;
    }

    @PostMapping("/{diagnosisId}/feedback")
    public ApiResponse<Void> save(
        @PathVariable Long diagnosisId,
        @Valid @RequestBody DiagnosisFeedbackRequest request
    ) {
        feedbackService.save(diagnosisId, request);
        return ApiResponse.success("诊断反馈已保存", null);
    }
}

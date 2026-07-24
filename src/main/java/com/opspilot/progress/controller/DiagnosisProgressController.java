package com.opspilot.progress.controller;

import com.opspilot.progress.service.ProgressEventService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 诊断进度 SSE 入口；Controller 只处理 HTTP 订阅参数，实际补发/推送由 serviceImpl 负责。 */
@RestController
@RequestMapping("/api/v1/diagnoses")
public class DiagnosisProgressController {

    private final ProgressEventService progressEventService;

    public DiagnosisProgressController(ProgressEventService progressEventService) {
        this.progressEventService = progressEventService;
    }

    @GetMapping(value = "/{diagnosisId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8")
    public SseEmitter events(
        @PathVariable Long diagnosisId,
        @RequestHeader(value = "Last-Event-ID", required = false) Long lastEventId
    ) {
        return progressEventService.subscribe(diagnosisId, lastEventId);
    }
}

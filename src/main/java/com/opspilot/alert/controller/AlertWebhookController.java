package com.opspilot.alert.controller;

import com.opspilot.alert.dto.AlertManagerPayload;
import com.opspilot.alert.dto.AlertIngestionResult;
import com.opspilot.alert.service.AlertIngestionService;
import com.opspilot.shared.api.ApiResponse;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/alerts")
public class AlertWebhookController {

    private final AlertIngestionService alertIngestionService;

    public AlertWebhookController(AlertIngestionService alertIngestionService) {
        this.alertIngestionService = alertIngestionService;
    }

    @PostMapping("/webhook")
    public ResponseEntity<ApiResponse<Map<String, Long>>> receive(@Valid @RequestBody AlertManagerPayload payload) {
        AlertIngestionResult result = alertIngestionService.ingest(payload.toIncomingAlert());
        return ResponseEntity.status(HttpStatus.ACCEPTED)
            .body(ApiResponse.success("告警已接收", Map.of("alertId", result.alertId())));
    }
}

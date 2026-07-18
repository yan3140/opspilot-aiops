package com.opspilot.alert.api;

import com.opspilot.alert.application.AlertIngestionResult;
import com.opspilot.alert.application.AlertIngestionService;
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
    public ResponseEntity<Map<String, Long>> receive(@Valid @RequestBody AlertmanagerPayload payload) {
        AlertIngestionResult result = alertIngestionService.ingest(payload.toIncomingAlert());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("alertId", result.alertId()));
    }
}

package com.opspilot.alert.api;

import com.opspilot.alert.application.AlertRateLimitedException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class AlertApiExceptionHandler {

    @ExceptionHandler(AlertRateLimitedException.class)
    public ResponseEntity<Map<String, String>> handleRateLimit(AlertRateLimitedException exception) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
            .body(Map.of("error", "RATE_LIMITED"));
    }
}

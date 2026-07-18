package com.opspilot.alert.dto;

public record AlertIngestionResult(Long alertId) {

    public static AlertIngestionResult accepted(Long alertId) {
        return new AlertIngestionResult(alertId);
    }
}

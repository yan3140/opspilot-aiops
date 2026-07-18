package com.opspilot.alert.application;

public record AlertIngestionResult(Long alertId) {

    public static AlertIngestionResult accepted(Long alertId) {
        return new AlertIngestionResult(alertId);
    }
}

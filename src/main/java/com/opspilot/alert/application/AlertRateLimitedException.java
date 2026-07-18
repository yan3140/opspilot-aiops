package com.opspilot.alert.application;

public class AlertRateLimitedException extends RuntimeException {

    public AlertRateLimitedException() {
        super("Alert ingestion rate limit exceeded");
    }
}

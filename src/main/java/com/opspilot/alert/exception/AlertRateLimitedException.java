package com.opspilot.alert.exception;

public class AlertRateLimitedException extends RuntimeException {

    public AlertRateLimitedException() {
        super("Alert ingestion rate limit exceeded");
    }
}

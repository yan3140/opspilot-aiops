package com.opspilot.alert.application;

public record AlertSuppressionResult(AlertDecision decision, long count, long ttlSeconds) {
}

package com.opspilot.alert.dto;

public record AlertSuppressionResult(AlertDecision decision, long count, long ttlSeconds) {
}

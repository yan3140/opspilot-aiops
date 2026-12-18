package com.opspilot.alert.dto;

/** 单次后台异步统计刷库的执行摘要。 */
public record AlertStatsFlushResult(
    int batchesFlushed,
    int alertsUpdated,
    long totalDelta,
    boolean failed
) {
}

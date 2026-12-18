package com.opspilot.alert.dto;

import java.time.Instant;

/** 从 Redis 独立统计缓冲中原子取出的单条告警增量记录。 */
public record AlertStatDelta(Long alertId, long delta, Instant lastSeenAt) {

    public AlertStatDelta {
        if (alertId == null) {
            throw new IllegalArgumentException("alertId must not be null");
        }
        if (delta <= 0) {
            throw new IllegalArgumentException("delta must be positive");
        }
        if (lastSeenAt == null) {
            throw new IllegalArgumentException("lastSeenAt must not be null");
        }
    }
}

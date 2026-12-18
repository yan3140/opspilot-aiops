package com.opspilot.alert.dto;

/**
 * PostgreSQL 告警幂等落库结果。
 * 通过 {@code created} 区分“本次事务实际新建告警并写入首次 Outbox”与“指纹冲突后命中已有告警”，
 * 便于上游在缓存重建或回填失败恢复路径中决定是否累加重复统计。
 */
public record AlertPersistenceResult(Long alertId, boolean created) {

    public AlertPersistenceResult {
        if (alertId == null) {
            throw new IllegalArgumentException("alertId must not be null");
        }
    }

    public static AlertPersistenceResult created(Long alertId) {
        return new AlertPersistenceResult(alertId, true);
    }

    public static AlertPersistenceResult existing(Long alertId) {
        return new AlertPersistenceResult(alertId, false);
    }

    public AlertIngestionResult toIngestionResult() {
        return AlertIngestionResult.accepted(alertId);
    }
}

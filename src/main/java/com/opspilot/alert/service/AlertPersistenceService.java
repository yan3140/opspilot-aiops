package com.opspilot.alert.service;

import com.opspilot.alert.dto.AlertPersistenceResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.support.AlertFingerprint;

/** 在独立 PostgreSQL 事务中执行告警与首次 Outbox 的幂等落库。 */
public interface AlertPersistenceService {

    /**
     * 以稳定指纹唯一约束为边界幂等查建告警。
     * 仅本次事务真正插入 alert 时同事务写入首次 Outbox；指纹冲突命中既有告警时只返回已有 alertId。
     */
    AlertPersistenceResult saveOrFind(AlertFingerprint fingerprint, IncomingAlert alert);
}

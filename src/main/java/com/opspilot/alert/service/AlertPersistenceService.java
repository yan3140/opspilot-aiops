package com.opspilot.alert.service;

import com.opspilot.alert.dto.AlertIngestionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.support.AlertFingerprint;

/** 在独立 PostgreSQL 事务中持久化告警、发生记录与 Outbox 事件。 */
public interface AlertPersistenceService {

    AlertIngestionResult saveAccepted(AlertFingerprint fingerprint, IncomingAlert alert);

    AlertIngestionResult recordDuplicateOrRecover(AlertFingerprint fingerprint, IncomingAlert alert);
}

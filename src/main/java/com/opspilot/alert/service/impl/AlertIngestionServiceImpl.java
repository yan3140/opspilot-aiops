package com.opspilot.alert.service.impl;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertIngestionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.exception.AlertRateLimitedException;
import com.opspilot.alert.service.AlertIngestionService;
import com.opspilot.alert.service.AlertPersistenceService;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.alert.support.TransientDatabaseRetryExecutor;
import com.opspilot.observability.support.OpsPilotMetrics;
import org.springframework.stereotype.Service;

/** 告警接入编排：Redis 决策只执行一次，数据库工作可在独立事务中进行有限重试。 */
@Service
public class AlertIngestionServiceImpl implements AlertIngestionService {

    private final AlertSuppressionService alertSuppressionService;
    private final AlertPersistenceService alertPersistenceService;
    private final TransientDatabaseRetryExecutor databaseRetryExecutor;
    private final OpsPilotMetrics metrics;

    public AlertIngestionServiceImpl(
        AlertSuppressionService alertSuppressionService,
        AlertPersistenceService alertPersistenceService,
        TransientDatabaseRetryExecutor databaseRetryExecutor,
        OpsPilotMetrics metrics
    ) {
        this.alertSuppressionService = alertSuppressionService;
        this.alertPersistenceService = alertPersistenceService;
        this.databaseRetryExecutor = databaseRetryExecutor;
        this.metrics = metrics;
    }

    /**
     * 先完成 Redis 限流与去重，再只对 PostgreSQL 动作重试，避免一次请求重复增加 Redis 计数。
     */
    @Override
    public AlertIngestionResult ingest(IncomingAlert alert) {
        metrics.recordAlertReceived(alert);
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        return switch (alertSuppressionService.suppress(fingerprint).decision()) {
            case ACCEPTED -> databaseRetryExecutor.execute(
                () -> alertPersistenceService.saveAccepted(fingerprint, alert)
            );
            case DUPLICATE -> {
                metrics.recordAlertSuppressed(AlertDecision.DUPLICATE, alert);
                yield databaseRetryExecutor.execute(
                    () -> alertPersistenceService.recordDuplicateOrRecover(fingerprint, alert)
                );
            }
            case RATE_LIMITED -> {
                metrics.recordAlertSuppressed(AlertDecision.RATE_LIMITED, alert);
                throw new AlertRateLimitedException();
            }
        };
    }
}

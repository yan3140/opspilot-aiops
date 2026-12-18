package com.opspilot.alert.service.impl;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertIngestionResult;
import com.opspilot.alert.dto.AlertPersistenceResult;
import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.exception.AlertIngestionPendingException;
import com.opspilot.alert.exception.AlertRateLimitedException;
import com.opspilot.alert.service.AlertIngestionService;
import com.opspilot.alert.service.AlertPersistenceService;
import com.opspilot.alert.service.AlertStatsBufferService;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.alert.support.TransientDatabaseRetryExecutor;
import com.opspilot.observability.support.OpsPilotMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 告警接入编排：
 * <ol>
 *   <li>每次 Webhook 只执行一次入口 Redis Lua（限流 + PENDING/CONFIRMED 状态判定 + CONFIRMED 独立统计累加）。</li>
 *   <li>CONFIRMED 命中直接零 SQL 返回 202；PENDING 命中直接零 SQL 抛 503；RATE_LIMITED 抛 429。</li>
 *   <li>仅拿到 PENDING 租约的请求进入独立事务重试写库，待事务真正提交后再回填 CONFIRMED；
 *       若命中既有告警（缓存到期或回填恢复重建），额外尽力记录一次重复统计；写库耗尽失败时按 token 尽力释放 PENDING 占位。</li>
 * </ol>
 */
@Service
public class AlertIngestionServiceImpl implements AlertIngestionService {

    private static final Logger LOG = LoggerFactory.getLogger(AlertIngestionServiceImpl.class);

    private final AlertSuppressionService alertSuppressionService;
    private final AlertPersistenceService alertPersistenceService;
    private final AlertStatsBufferService alertStatsBufferService;
    private final TransientDatabaseRetryExecutor databaseRetryExecutor;
    private final OpsPilotMetrics metrics;

    public AlertIngestionServiceImpl(
        AlertSuppressionService alertSuppressionService,
        AlertPersistenceService alertPersistenceService,
        AlertStatsBufferService alertStatsBufferService,
        TransientDatabaseRetryExecutor databaseRetryExecutor,
        OpsPilotMetrics metrics
    ) {
        this.alertSuppressionService = alertSuppressionService;
        this.alertPersistenceService = alertPersistenceService;
        this.alertStatsBufferService = alertStatsBufferService;
        this.databaseRetryExecutor = databaseRetryExecutor;
        this.metrics = metrics;
    }

    @Override
    public AlertIngestionResult ingest(IncomingAlert alert) {
        metrics.recordAlertReceived(alert);
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        AlertSuppressionResult suppression = alertSuppressionService.suppress(fingerprint);
        return switch (suppression.decision()) {
            case ACCEPTED -> persistAndConfirm(fingerprint, alert, suppression.leaseToken());
            case PENDING -> {
                metrics.recordAlertSuppressed(AlertDecision.PENDING, alert);
                throw new AlertIngestionPendingException();
            }
            case DUPLICATE -> {
                metrics.recordAlertSuppressed(AlertDecision.DUPLICATE, alert);
                if (!suppression.statsRecorded()) {
                    metrics.recordAlertStatsRecordFailure(alert);
                    LOG.warn(
                        "已确认告警 {} 命中 Redis 缓存但统计累加失败（不影响返回 202），fingerprint={}",
                        suppression.alertId(),
                        fingerprint.value()
                    );
                }
                yield AlertIngestionResult.accepted(suppression.alertId());
            }
            case RATE_LIMITED -> {
                metrics.recordAlertSuppressed(AlertDecision.RATE_LIMITED, alert);
                throw new AlertRateLimitedException();
            }
        };
    }

    private AlertIngestionResult persistAndConfirm(
        AlertFingerprint fingerprint,
        IncomingAlert alert,
        String leaseToken
    ) {
        AlertPersistenceResult persisted;
        try {
            // 事务边界在 AlertPersistenceServiceImpl.saveOrFind 内；方法正常返回即代表 PostgreSQL 已提交。
            persisted = databaseRetryExecutor.execute(
                () -> alertPersistenceService.saveOrFind(fingerprint, alert)
            );
        } catch (RuntimeException databaseFailure) {
            rollbackPendingLeaseQuietly(fingerprint, leaseToken, databaseFailure);
            throw databaseFailure;
        }
        if (!persisted.created()) {
            // 缓存过期或回填恢复路径命中了既有告警，也算一次重复投递；首条新建时数据库已有初始计数 1。
            recordDuplicateStatQuietly(persisted.alertId(), alert);
        }
        confirmLeaseQuietly(fingerprint, leaseToken, persisted.alertId(), alert);
        return persisted.toIngestionResult();
    }

    private void recordDuplicateStatQuietly(Long alertId, IncomingAlert alert) {
        try {
            alertStatsBufferService.recordDuplicate(alertId);
        } catch (RuntimeException statsFailure) {
            metrics.recordAlertStatsRecordFailure(alert);
            LOG.warn("缓存重建命中既有告警 {} 后记录重复统计失败（不影响返回 202）", alertId, statsFailure);
        }
    }

    private void confirmLeaseQuietly(
        AlertFingerprint fingerprint,
        String leaseToken,
        Long alertId,
        IncomingAlert alert
    ) {
        try {
            boolean confirmed = alertSuppressionService.confirm(fingerprint, leaseToken, alertId);
            if (!confirmed) {
                // 租约可能已过期并被其他请求接管或确认；PostgreSQL 已提交，当前请求仍可返回可信 alertId。
                LOG.warn(
                    "告警 {} 已提交 PostgreSQL，但 Redis CONFIRMED 回填未命中原 PENDING token（可能已由其他请求接管），fingerprint={}",
                    alertId,
                    fingerprint.value()
                );
            }
        } catch (RuntimeException backfillFailure) {
            // 数据库已提交，回填失败不影响返回 202；短租约到期后下一次投递会通过幂等查建重建缓存。
            metrics.recordAlertBackfillFailure(alert);
            LOG.warn(
                "告警 {} 已提交 PostgreSQL，但 Redis CONFIRMED 回填失败，等待短租约到期后重建缓存，fingerprint={}",
                alertId,
                fingerprint.value(),
                backfillFailure
            );
        }
    }

    private void rollbackPendingLeaseQuietly(
        AlertFingerprint fingerprint,
        String leaseToken,
        RuntimeException primaryFailure
    ) {
        try {
            alertSuppressionService.rollback(fingerprint, leaseToken);
        } catch (RuntimeException rollbackFailure) {
            // 清理失败不得掩盖原始数据库异常；兜底由短租约 TTL 自动释放资格。
            primaryFailure.addSuppressed(rollbackFailure);
            LOG.warn(
                "告警落库失败后清理 Redis PENDING 占位失败，将等待短租约过期释放，fingerprint={}",
                fingerprint.value(),
                rollbackFailure
            );
        }
    }
}

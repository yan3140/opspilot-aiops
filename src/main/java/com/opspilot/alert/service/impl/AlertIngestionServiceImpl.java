package com.opspilot.alert.service.impl;

import com.opspilot.alert.dto.AlertIngestionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.entity.AlertOccurrenceEntity;
import com.opspilot.alert.exception.AlertRateLimitedException;
import com.opspilot.alert.repository.AlertOccurrenceRepository;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.service.AlertIngestionService;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.event.entity.OutboxEventEntity;
import com.opspilot.event.repository.OutboxEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 告警接入的事务入口：首次告警必须与后续 Outbox 事件一起提交。 */
@Service
public class AlertIngestionServiceImpl implements AlertIngestionService {

    private final AlertSuppressionService alertSuppressionService;
    private final AlertRepository alertRepository;
    private final AlertOccurrenceRepository alertOccurrenceRepository;
    private final OutboxEventRepository outboxEventRepository;

    public AlertIngestionServiceImpl(
        AlertSuppressionService alertSuppressionService,
        AlertRepository alertRepository,
        AlertOccurrenceRepository alertOccurrenceRepository,
        OutboxEventRepository outboxEventRepository
    ) {
        this.alertSuppressionService = alertSuppressionService;
        this.alertRepository = alertRepository;
        this.alertOccurrenceRepository = alertOccurrenceRepository;
        this.outboxEventRepository = outboxEventRepository;
    }

    /** Redis 只负责快速判定；本事务只覆盖 PostgreSQL 的告警与 Outbox 写入。 */
    @Override
    @Transactional
    public AlertIngestionResult ingest(IncomingAlert alert) {
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        return switch (alertSuppressionService.suppress(fingerprint).decision()) {
            case ACCEPTED -> saveAcceptedAlert(fingerprint, alert);
            case DUPLICATE -> recordDuplicate(fingerprint, alert);
            case RATE_LIMITED -> throw new AlertRateLimitedException();
        };
    }

    private AlertIngestionResult saveAcceptedAlert(AlertFingerprint fingerprint, IncomingAlert alert) {
        AlertEntity savedAlert = alertRepository.save(new AlertEntity(fingerprint, alert));
        outboxEventRepository.save(OutboxEventEntity.alertAccepted(savedAlert.id(), alert.service()));
        return AlertIngestionResult.accepted(savedAlert.id());
    }

    private AlertIngestionResult recordDuplicate(AlertFingerprint fingerprint, IncomingAlert alert) {
        // Redis 已判重但数据库不存在意味着此前首次写入未完成，不能伪造新的聚合记录。
        AlertEntity existingAlert = alertRepository.findByFingerprint(fingerprint.value())
            .orElseThrow(() -> new IllegalStateException("Redis accepted a duplicate without a persisted alert"));
        existingAlert.recordDuplicate();
        alertOccurrenceRepository.save(new AlertOccurrenceEntity(existingAlert, alert));
        return AlertIngestionResult.accepted(existingAlert.id());
    }
}

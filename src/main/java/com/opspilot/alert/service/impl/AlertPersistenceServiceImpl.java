package com.opspilot.alert.service.impl;

import com.opspilot.alert.dto.AlertIngestionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.entity.AlertOccurrenceEntity;
import com.opspilot.alert.repository.AlertOccurrenceRepository;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.service.AlertPersistenceService;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.event.entity.OutboxEventEntity;
import com.opspilot.event.repository.OutboxEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 告警持久化事务实现。
 * 独立 ServiceImpl 使每次数据库重试都经过 Spring 代理并开启一个全新事务，且不会重复执行 Redis Lua。
 */
@Service
public class AlertPersistenceServiceImpl implements AlertPersistenceService {

    private final AlertRepository alertRepository;
    private final AlertOccurrenceRepository alertOccurrenceRepository;
    private final OutboxEventRepository outboxEventRepository;

    public AlertPersistenceServiceImpl(
        AlertRepository alertRepository,
        AlertOccurrenceRepository alertOccurrenceRepository,
        OutboxEventRepository outboxEventRepository
    ) {
        this.alertRepository = alertRepository;
        this.alertOccurrenceRepository = alertOccurrenceRepository;
        this.outboxEventRepository = outboxEventRepository;
    }

    /** 告警与 Outbox 必须在同一事务成功或回滚，不能出现只有一方落库。 */
    @Override
    @Transactional
    public AlertIngestionResult saveAccepted(AlertFingerprint fingerprint, IncomingAlert alert) {
        return saveAlertAndOutbox(fingerprint, alert);
    }

    /**
     * Redis 已判重但数据库无记录时，说明此前首次落库失败；此时重建主告警和 Outbox 恢复链路。
     */
    @Override
    @Transactional
    public AlertIngestionResult recordDuplicateOrRecover(AlertFingerprint fingerprint, IncomingAlert alert) {
        return alertRepository.selectByFingerprint(fingerprint.value())
            .map(existingAlert -> recordOccurrence(existingAlert, alert))
            .orElseGet(() -> saveAlertAndOutbox(fingerprint, alert));
    }

    private AlertIngestionResult saveAlertAndOutbox(AlertFingerprint fingerprint, IncomingAlert alert) {
        AlertEntity savedAlert = new AlertEntity(fingerprint, alert);
        alertRepository.insert(savedAlert);
        outboxEventRepository.insert(OutboxEventEntity.alertAccepted(savedAlert.id(), alert.service()));
        return AlertIngestionResult.accepted(savedAlert.id());
    }

    private AlertIngestionResult recordOccurrence(AlertEntity existingAlert, IncomingAlert alert) {
        existingAlert.recordDuplicate();
        // JPA 脏检查已移除，聚合计数必须显式更新；两条 SQL 仍受同一事务保护。
        alertRepository.updateById(existingAlert);
        alertOccurrenceRepository.insert(new AlertOccurrenceEntity(existingAlert, alert));
        return AlertIngestionResult.accepted(existingAlert.id());
    }
}

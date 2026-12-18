package com.opspilot.alert.service.impl;

import com.opspilot.alert.dto.AlertPersistenceResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.service.AlertPersistenceService;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.event.entity.OutboxEventEntity;
import com.opspilot.event.repository.OutboxEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 告警持久化事务实现。
 * 独立 ServiceImpl 使每次数据库重试都经过 Spring 代理并开启一个全新事务，且方法返回即代表事务已提交，
 * 便于上层在事务提交后再安全回填 Redis CONFIRMED 状态。
 */
@Service
public class AlertPersistenceServiceImpl implements AlertPersistenceService {

    private final AlertRepository alertRepository;
    private final OutboxEventRepository outboxEventRepository;

    public AlertPersistenceServiceImpl(
        AlertRepository alertRepository,
        OutboxEventRepository outboxEventRepository
    ) {
        this.alertRepository = alertRepository;
        this.outboxEventRepository = outboxEventRepository;
    }

    /**
     * 以 PostgreSQL 默认 READ COMMITTED + UNIQUE(fingerprint) 保证并发下只创建一条告警和一条首次 Outbox。
     * 重复统计与明细不再在 Webhook 同步事务中写入；若 Outbox 插入失败，整个事务回滚。
     */
    @Override
    @Transactional
    public AlertPersistenceResult saveOrFind(AlertFingerprint fingerprint, IncomingAlert alert) {
        AlertEntity candidate = new AlertEntity(fingerprint, alert);
        Long insertedId = alertRepository.insertIgnoreConflictReturningId(candidate);
        if (insertedId != null) {
            // 仅实际插入新告警的路径创建首次 Outbox，二者处于同一事务边界。
            outboxEventRepository.insert(OutboxEventEntity.alertAccepted(insertedId, alert.service()));
            return AlertPersistenceResult.created(insertedId);
        }
        // 冲突时另一条并发事务可能刚提交，在 READ COMMITTED 下用下一条 SQL 读取最新已提交的 alertId。
        Long existingId = alertRepository.selectIdByFingerprint(fingerprint.value());
        if (existingId == null) {
            throw new IllegalStateException("告警指纹唯一冲突后未查询到已有告警记录: " + fingerprint.value());
        }
        return AlertPersistenceResult.existing(existingId);
    }
}

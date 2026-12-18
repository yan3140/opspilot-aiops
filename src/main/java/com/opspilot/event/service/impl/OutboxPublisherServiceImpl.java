package com.opspilot.event.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.event.config.KafkaTopics;
import com.opspilot.event.entity.OutboxEventEntity;
import com.opspilot.event.repository.OutboxEventRepository;
import com.opspilot.event.service.OutboxPublisherService;
import java.util.concurrent.TimeUnit;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 将已提交的 Outbox 事件异步投递到 Kafka。
 * 仅在 Kafka broker 确认成功后标记 published，失败保留记录供下次调度重试。
 */
@Service
// CDC 与轮询只能选择一种发布机制；保留轮询供显式回滚及原有测试使用。
@ConditionalOnProperty(name = "opspilot.event.publisher-mode", havingValue = "polling", matchIfMissing = true)
public class OutboxPublisherServiceImpl implements OutboxPublisherService {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxPublisherServiceImpl.class);
    private static final int BATCH_SIZE = 100;
    private static final long SEND_TIMEOUT_SECONDS = 3;

    private final OutboxEventRepository repository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OutboxPublisherServiceImpl(
        OutboxEventRepository repository,
        KafkaTemplate<String, String> kafkaTemplate
    ) {
        this.repository = repository;
        this.kafkaTemplate = kafkaTemplate;
    }

    /** 领取未发布事件后同步等待 Kafka ACK，避免“已标记但消息未发出”的丢失窗口。 */
    @Scheduled(fixedDelay = 500)
    @Transactional
    public void publishPending() {
        for (OutboxEventEntity event : repository.claimUnpublished(BATCH_SIZE)) {
            try {
                String payload = objectMapper.writeValueAsString(event.payload());
                kafkaTemplate.send(KafkaTopics.ALERT_ACCEPTED, event.service(), payload)
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                event.markPublished();
                // MyBatis 没有 JPA 脏检查，收到 Kafka ACK 后必须显式持久化发布状态。
                repository.updateById(event);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                LOG.warn("Outbox 发布线程被中断，停止本批次，eventId={}", event.eventId());
                return;
            } catch (Exception exception) {
                LOG.warn(
                    "Outbox 事件投递失败，保留待下次重试，eventId={}, error={}",
                    event.eventId(),
                    exception.toString()
                );
            }
        }
    }
}

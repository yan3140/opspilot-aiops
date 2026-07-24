package com.opspilot.diagnosis.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import com.opspilot.diagnosis.exception.AlertEventSchemaException;
import com.opspilot.diagnosis.repository.DiagnosisTaskRepository;
import com.opspilot.diagnosis.service.AlertAcceptedConsumerService;
import com.opspilot.event.config.KafkaTopics;
import com.opspilot.event.dto.AlertAcceptedEvent;
import com.opspilot.progress.service.ProgressEventService;
import java.util.Map;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Kafka 告警事件的幂等事务消费者实现。 */
@Service
public class AlertAcceptedConsumerServiceImpl implements AlertAcceptedConsumerService {

    private final DiagnosisTaskRepository diagnosisTaskRepository;
    private final ProgressEventService progressEventService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AlertAcceptedConsumerServiceImpl(
        DiagnosisTaskRepository diagnosisTaskRepository,
        ProgressEventService progressEventService
    ) {
        this.diagnosisTaskRepository = diagnosisTaskRepository;
        this.progressEventService = progressEventService;
    }

    /** Kafka listener 返回前数据库事务必须成功；抛出异常时由容器错误处理器决定重试。 */
    @KafkaListener(
        topics = KafkaTopics.ALERT_ACCEPTED,
        groupId = "${spring.kafka.consumer.group-id:opspilot-diagnosis}"
    )
    @Transactional
    public void onAlertAccepted(String payload) {
        AlertAcceptedEvent event;
        try {
            event = objectMapper.readValue(payload, AlertAcceptedEvent.class);
        } catch (JsonProcessingException exception) {
            throw new AlertEventSchemaException("告警事件 JSON 不符合契约", exception);
        }
        consume(event);
    }

    /** 诊断任务与首个进度事件同事务提交；重复 eventId 直接返回，不重复产生进度。 */
    @Override
    @Transactional
    public void consume(AlertAcceptedEvent event) {
        validateSchema(event);
        if (diagnosisTaskRepository.selectBySourceEventId(event.eventId()).isPresent()) {
            return;
        }
        DiagnosisTaskEntity task = DiagnosisTaskEntity.pending(event);
        diagnosisTaskRepository.insert(task);
        progressEventService.append(task.id(), "DIAGNOSIS_CREATED", Map.of(
            "status", task.status().name(),
            "alertId", task.alertId(),
            "message", "诊断任务已创建"
        ));
    }

    private void validateSchema(AlertAcceptedEvent event) {
        if (event.eventId() == null || event.alertId() == null
            || event.service() == null || event.service().isBlank()) {
            throw new AlertEventSchemaException("告警事件缺少 eventId、alertId 或 service");
        }
    }
}

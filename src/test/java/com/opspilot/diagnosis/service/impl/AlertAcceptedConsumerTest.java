package com.opspilot.diagnosis.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.diagnosis.dto.DiagnosisStatus;
import com.opspilot.diagnosis.repository.DiagnosisTaskRepository;
import com.opspilot.diagnosis.service.AlertAcceptedConsumerService;
import com.opspilot.event.config.KafkaTopics;
import com.opspilot.event.dto.AlertAcceptedEvent;
import com.opspilot.progress.repository.ProgressEventRepository;
import com.opspilot.support.TestInfrastructureConfiguration;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.support.KafkaHeaders;

@SpringBootTest
@Import(TestInfrastructureConfiguration.class)
class AlertAcceptedConsumerTest {

    @Autowired
    private AlertAcceptedConsumerService consumerService;

    @Autowired
    private AlertRepository alertRepository;

    @Autowired
    private DiagnosisTaskRepository diagnosisTaskRepository;

    @Autowired
    private ProgressEventRepository progressEventRepository;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private ConsumerFactory<String, String> consumerFactory;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @Test
    void consumes_the_same_event_twice_but_creates_one_task_and_one_initial_progress_event() {
        IncomingAlert incoming = IncomingAlert.sample(
            "diagnosis-idempotency", "prod", "HighLatency", Map.of("case", UUID.randomUUID().toString())
        );
        AlertEntity alert = new AlertEntity(AlertFingerprint.from(incoming), incoming);
        alertRepository.insert(alert);
        UUID eventId = UUID.randomUUID();
        AlertAcceptedEvent event = new AlertAcceptedEvent(eventId, alert.id(), incoming.service());

        consumerService.consume(event);
        consumerService.consume(event);

        var task = diagnosisTaskRepository.selectBySourceEventId(eventId).orElseThrow();
        assertThat(task.status()).isEqualTo(DiagnosisStatus.PENDING);
        assertThat(diagnosisTaskRepository.countBySourceEventId(eventId)).isEqualTo(1);
        assertThat(progressEventRepository.countByDiagnosisTaskId(task.id())).isEqualTo(1);
    }

    @Test
    void consumes_a_valid_alert_event_from_the_real_kafka_topic() throws Exception {
        IncomingAlert incoming = IncomingAlert.sample(
            "diagnosis-kafka", "prod", "HighLatency", Map.of("case", UUID.randomUUID().toString())
        );
        AlertEntity alert = new AlertEntity(AlertFingerprint.from(incoming), incoming);
        alertRepository.insert(alert);
        UUID eventId = UUID.randomUUID();
        String payload = """
            {"eventId":"%s","alertId":%d,"service":"%s"}
            """.formatted(eventId, alert.id(), incoming.service());

        awaitListenerAssignment();
        kafkaTemplate.send(KafkaTopics.ALERT_ACCEPTED, incoming.service(), payload).get();

        await(Duration.ofSeconds(10), () -> diagnosisTaskRepository.countBySourceEventId(eventId) == 1);
        assertThat(diagnosisTaskRepository.selectBySourceEventId(eventId)).isPresent();
    }

    @Test
    void acknowledges_each_kafka_record_only_after_its_listener_returns_successfully() {
        assertThat(listenerRegistry.getListenerContainers()).isNotEmpty().allSatisfy(container ->
            assertThat(container.getContainerProperties().getAckMode())
                .isEqualTo(ContainerProperties.AckMode.RECORD)
        );
    }

    @Test
    void sends_a_malformed_event_directly_to_the_fixed_dead_letter_topic_with_source_headers()
        throws Exception {
        String key = "malformed-" + UUID.randomUUID();
        try (Consumer<String, String> consumer = consumerFactory.createConsumer(
            "task6-dlt-verifier-" + UUID.randomUUID(),
            "malformed-verifier"
        )) {
            consumer.subscribe(List.of(KafkaTopics.ALERT_ACCEPTED_DLT));
            consumer.poll(Duration.ofSeconds(2));
            Instant sentAt = Instant.now();

            kafkaTemplate.send(KafkaTopics.ALERT_ACCEPTED, key, "{}").get();

            ConsumerRecord<String, String> deadLetter = awaitRecord(consumer, key, Duration.ofSeconds(10));
            assertThat(Duration.between(sentAt, Instant.now())).isLessThan(Duration.ofSeconds(3));
            assertThat(deadLetter.topic()).isEqualTo(KafkaTopics.ALERT_ACCEPTED_DLT);
            assertThat(headerText(deadLetter, KafkaHeaders.DLT_ORIGINAL_TOPIC))
                .isEqualTo(KafkaTopics.ALERT_ACCEPTED);
            assertThat(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_PARTITION)).isNotNull();
            assertThat(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_OFFSET)).isNotNull();
            assertThat(deadLetter.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_FQCN)).isNotNull();
        }
    }

    @Test
    void retries_a_database_failure_three_times_before_sending_it_to_the_dead_letter_topic()
        throws Exception {
        String key = "retryable-" + UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String payload = """
            {"eventId":"%s","alertId":9000000000,"service":"missing-alert"}
            """.formatted(eventId);
        try (Consumer<String, String> consumer = consumerFactory.createConsumer(
            "task6-retry-verifier-" + UUID.randomUUID(),
            "retry-verifier"
        )) {
            consumer.subscribe(List.of(KafkaTopics.ALERT_ACCEPTED_DLT));
            consumer.poll(Duration.ofSeconds(2));
            Instant sentAt = Instant.now();

            kafkaTemplate.send(KafkaTopics.ALERT_ACCEPTED, key, payload).get();

            ConsumerRecord<String, String> deadLetter = awaitRecord(consumer, key, Duration.ofSeconds(15));
            assertThat(Duration.between(sentAt, Instant.now())).isGreaterThanOrEqualTo(Duration.ofSeconds(6));
            assertThat(headerText(deadLetter, KafkaHeaders.DLT_ORIGINAL_TOPIC))
                .isEqualTo(KafkaTopics.ALERT_ACCEPTED);
            assertThat(deadLetter.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_FQCN)).isNotNull();
            assertThat(diagnosisTaskRepository.countBySourceEventId(eventId)).isZero();
        }
    }

    private void await(Duration timeout, BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        assertThat(condition.getAsBoolean()).as("condition became true before timeout").isTrue();
    }

    /**
     * 测试环境使用 auto.offset.reset=latest；若在分区分配完成前发送消息，监听器会从消息之后开始消费。
     * 显式等待分配完成，确保此测试验证的是消费语义而非容器启动时序。
     */
    private void awaitListenerAssignment() throws InterruptedException {
        await(Duration.ofSeconds(10), () -> listenerRegistry.getListenerContainers().stream()
            .anyMatch(container -> container.isRunning() && !container.getAssignedPartitions().isEmpty()));
    }

    private ConsumerRecord<String, String> awaitRecord(
        Consumer<String, String> consumer,
        String key,
        Duration timeout
    ) {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(250))) {
                if (key.equals(record.key())) {
                    return record;
                }
            }
        }
        throw new AssertionError("未在超时前收到 key=" + key + " 的死信消息");
    }

    private String headerText(ConsumerRecord<String, String> record, String headerName) {
        return new String(record.headers().lastHeader(headerName).value(), StandardCharsets.UTF_8);
    }
}

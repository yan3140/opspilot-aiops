package com.opspilot.event.config;

import com.opspilot.diagnosis.exception.AlertEventSchemaException;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.util.backoff.BackOff;

/** Kafka 消费失败的重试与死信投递配置。 */
@Configuration
public class KafkaErrorConfiguration {

    /** 初次失败后按 1、2、4 秒重试三次，限制故障消息占用消费线程的时间。 */
    @Bean
    BackOff retryBackOff() {
        var backOff = new ExponentialBackOffWithMaxRetries(3);
        backOff.setInitialInterval(1_000L);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(4_000L);
        return backOff;
    }

    /** 所有最终失败消息进入固定小写 `.dlt` 主题，并由 Spring Kafka 附加来源与异常头。 */
    @Bean
    DeadLetterPublishingRecoverer deadLetterPublishingRecoverer(KafkaTemplate<String, String> kafkaTemplate) {
        return new DeadLetterPublishingRecoverer(
            kafkaTemplate,
            (record, exception) -> new TopicPartition(KafkaTopics.ALERT_ACCEPTED_DLT, record.partition())
        );
    }

    /** 格式错误直接进 DLT；其余异常按 1、2、4 秒重试后再进入 DLT。 */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(
        DeadLetterPublishingRecoverer recoverer,
        BackOff retryBackOff
    ) {
        var errorHandler = new DefaultErrorHandler(recoverer, retryBackOff);
        errorHandler.addNotRetryableExceptions(AlertEventSchemaException.class);
        return errorHandler;
    }
}

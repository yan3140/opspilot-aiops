package com.opspilot.event.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Kafka topic 与 Outbox 定时调度配置。 */
@Configuration
@EnableScheduling
public class KafkaConfiguration {

    /** 同一 service 作为消息 key，可稳定落到同一分区。 */
    @Bean
    NewTopic alertAcceptedTopic() {
        return TopicBuilder.name(KafkaTopics.ALERT_ACCEPTED).partitions(6).replicas(1).build();
    }

    /** DLT 与原主题保持相同分区数，死信可保留原分区对应关系。 */
    @Bean
    NewTopic alertAcceptedDeadLetterTopic() {
        return TopicBuilder.name(KafkaTopics.ALERT_ACCEPTED_DLT).partitions(6).replicas(1).build();
    }
}

package com.opspilot.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.service.AlertIngestionService;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.event.config.KafkaTopics;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.annotation.Import;
import org.testcontainers.kafka.KafkaContainer;

@SpringBootTest
@Import(TestInfrastructureConfiguration.class)
class InfrastructureTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private AlertIngestionService alertIngestionService;

    @Autowired
    private AlertSuppressionService alertSuppressionService;

    @Autowired
    private KafkaContainer kafkaContainer;

    @Test
    void connects_to_local_data_infrastructure_and_applies_baseline_schema() throws Exception {
        assertThat(jdbcTemplate.queryForObject("select 1", Integer.class)).isEqualTo(1);
        assertThat(redisTemplate.execute((RedisCallback<String>) connection -> connection.ping()))
            .isEqualTo("PONG");

        try (var adminClient = AdminClient.create(Map.of(
            AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaContainer.getBootstrapServers()
        ))) {
            var topic = new NewTopic("infrastructure-test", 1, (short) 1);
            adminClient.createTopics(List.of(topic)).all().get(30, TimeUnit.SECONDS);
            assertThat(adminClient.listTopics().names().get(30, TimeUnit.SECONDS))
                .contains("infrastructure-test", KafkaTopics.ALERT_ACCEPTED, KafkaTopics.ALERT_ACCEPTED_DLT);
            var topicDescriptions = adminClient.describeTopics(List.of(
                KafkaTopics.ALERT_ACCEPTED,
                KafkaTopics.ALERT_ACCEPTED_DLT
            ))
                .allTopicNames()
                .get(30, TimeUnit.SECONDS);
            assertThat(topicDescriptions.get(KafkaTopics.ALERT_ACCEPTED).partitions())
                .hasSize(6);
            assertThat(topicDescriptions.get(KafkaTopics.ALERT_ACCEPTED_DLT).partitions())
                .hasSize(6);
            adminClient.deleteTopics(List.of("infrastructure-test")).all().get(30, TimeUnit.SECONDS);
        }

        Integer tableCount = jdbcTemplate.queryForObject(
            """
            select count(*)
            from information_schema.tables
            where table_schema = 'public'
              and table_name in (
                'alert', 'alert_occurrence', 'outbox_event', 'diagnosis_task',
                'diagnosis_evidence', 'diagnosis_result', 'progress_event', 'knowledge_document',
                'knowledge_chunk'
              )
            """,
            Integer.class
        );

        assertThat(tableCount).isEqualTo(9);
    }

    @Test
    void baseline_schema_documents_all_core_tables_and_columns_in_chinese() {
        Integer undocumentedTableCount = jdbcTemplate.queryForObject(
            """
            select count(*)
            from pg_class
            where relnamespace = 'public'::regnamespace
              and relkind = 'r'
              and relname in (
                'alert', 'alert_occurrence', 'outbox_event', 'diagnosis_task', 'diagnosis_evidence',
                'diagnosis_result', 'progress_event', 'knowledge_document', 'knowledge_chunk'
              )
              and obj_description(oid, 'pg_class') is null
            """,
            Integer.class
        );
        Integer undocumentedColumnCount = jdbcTemplate.queryForObject(
            """
            select count(*)
            from information_schema.columns
            where table_schema = 'public'
              and table_name in (
                'alert', 'alert_occurrence', 'outbox_event', 'diagnosis_task', 'diagnosis_evidence',
                'diagnosis_result', 'progress_event', 'knowledge_document', 'knowledge_chunk'
              )
              and col_description(
                    format('%I.%I', table_schema, table_name)::regclass,
                    ordinal_position
                  ) is null
            """,
            Integer.class
        );

        assertThat(undocumentedTableCount).isZero();
        assertThat(undocumentedColumnCount).isZero();
        assertThat(jdbcTemplate.queryForObject(
            "select obj_description('knowledge_chunk'::regclass, 'pg_class')", String.class
        )).isEqualTo("知识库文档分块与向量检索单元");
    }

    @Test
    void knowledge_chunk_matches_pgvector_store_contract_and_keeps_document_relation() {
        Map<String, String> columnTypes = jdbcTemplate.query(
            """
            select column_name, data_type
            from information_schema.columns
            where table_schema = 'public'
              and table_name = 'knowledge_chunk'
              and column_name in ('id', 'content', 'metadata', 'embedding', 'document_id', 'chunk_index')
            """,
            resultSet -> {
                Map<String, String> result = new java.util.HashMap<>();
                while (resultSet.next()) {
                    result.put(resultSet.getString("column_name"), resultSet.getString("data_type"));
                }
                return result;
            }
        );

        assertThat(columnTypes)
            .containsEntry("id", "uuid")
            .containsEntry("content", "text")
            .containsEntry("metadata", "jsonb")
            .containsEntry("embedding", "USER-DEFINED")
            .containsEntry("document_id", "bigint")
            .containsEntry("chunk_index", "integer");
        assertThat(jdbcTemplate.queryForObject(
            """
            select count(*)
            from information_schema.table_constraints
            where table_schema = 'public'
              and table_name = 'knowledge_chunk'
              and constraint_type = 'FOREIGN KEY'
            """,
            Integer.class
        )).isEqualTo(1);
    }

    @Test
    void accepts_an_alert_and_writes_its_outbox_event_in_the_same_database_transaction() {
        var result = alertIngestionService.ingest(IncomingAlert.sample(
            "checkout-infrastructure", "prod", "HighLatency", Map.of("zone", "cn-a")
        ));

        assertThat(jdbcTemplate.queryForObject(
            "select count(*) from alert where id = ?",
            Integer.class,
            result.alertId()
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "select count(*) from outbox_event where aggregate_id = ?",
            Integer.class,
            result.alertId()
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "select event_type from outbox_event where aggregate_id = ?",
            String.class,
            result.alertId()
        ))
            .isEqualTo("alert.accepted.v1");
    }

    @Test
    void recovers_alert_and_outbox_when_redis_is_duplicate_but_postgres_has_no_alert() {
        IncomingAlert alert = IncomingAlert.sample(
            "payment-recovery", "prod", "DatabaseUnavailable", Map.of("zone", "cn-recovery")
        );
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);

        // 模拟第一次请求已写入 Redis，但 PostgreSQL 事务最终失败并全部回滚。
        assertThat(alertSuppressionService.suppress(fingerprint).decision()).isEqualTo(AlertDecision.ACCEPTED);

        Long alertId = alertIngestionService.ingest(alert).alertId();

        assertThat(jdbcTemplate.queryForObject(
            "select count(*) from alert where fingerprint = ?",
            Integer.class,
            fingerprint.value()
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "select count(*) from outbox_event where aggregate_id = ?",
            Integer.class,
            alertId
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "select count(*) from alert_occurrence where alert_id = ?",
            Integer.class,
            alertId
        )).isZero();
    }
}

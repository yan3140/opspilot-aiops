package com.opspilot.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest
@Testcontainers
class InfrastructureTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
        .withExposedPorts(6379);

    @Container
    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer(
        DockerImageName.parse("apache/kafka:4.0.0")
    );

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Test
    void connects_to_local_data_infrastructure_and_applies_baseline_schema() throws Exception {
        assertThat(jdbcTemplate.queryForObject("select 1", Integer.class)).isEqualTo(1);
        assertThat(redisTemplate.execute((RedisCallback<String>) connection -> connection.ping()))
            .isEqualTo("PONG");

        try (var adminClient = AdminClient.create(Map.of(
            AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()
        ))) {
            var topic = new NewTopic("infrastructure-test", 1, (short) 1);
            adminClient.createTopics(List.of(topic)).all().get(30, TimeUnit.SECONDS);
            assertThat(adminClient.listTopics().names().get(30, TimeUnit.SECONDS))
                .contains("infrastructure-test");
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
}

package com.opspilot.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.service.AlertPersistenceService;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.event.config.KafkaTopics;
import com.opspilot.event.service.OutboxPublisherService;
import com.opspilot.progress.service.ProgressEventService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.HashSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.clients.consumer.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import com.github.dockerjava.api.model.ExposedPort;

/** 不生产模拟 Kafka 消息：真实 HTTP 接入、数据库提交、WAL、Debezium 与事务消费者闭环。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "opspilot.event.publisher-mode=cdc",
    "opspilot.event.cdc.health-enabled=false",
    "opspilot.alert.stats-flush.enabled=false",
    "spring.kafka.consumer.auto-offset-reset=earliest"
})
@Import(CdcOutboxIntegrationTest.Infrastructure.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CdcOutboxIntegrationTest {

    @Autowired @Qualifier("cdcConnect") GenericContainer<?> connect;
    @Autowired PostgreSQLContainer<?> postgres;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired AlertPersistenceService persistence;
    @Autowired TransactionTemplate transactions;
    @Autowired ApplicationContext context;
    @Autowired ConsumerFactory<String, String> consumers;
    @Autowired KafkaListenerEndpointRegistry listeners;
    @MockitoSpyBean ProgressEventService progress;
    @LocalServerPort int port;

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private int connectPort;

    @BeforeAll
    void register_real_connector_after_flyway() throws Exception {
        connectPort = connect.getMappedPort(8083);
        assertThat(context.getBeansOfType(OutboxPublisherService.class)).isEmpty();
        putConnector("opspilot-outbox-cdc", connectorConfig());
        await(Duration.ofSeconds(60), () -> running("opspilot-outbox-cdc"));
        await(Duration.ofSeconds(30), () -> listeners.getListenerContainers().stream()
            .anyMatch(listener -> !listener.getAssignedPartitions().isEmpty()));
    }

    @Test
    @Order(1)
    void webhook_commits_outbox_and_debezium_creates_one_task_with_original_key_and_payload() throws Exception {
        String service = "cdc-webhook-" + UUID.randomUUID();
        try (Consumer<String, String> reader = consumers.createConsumer("cdc-verifier-" + UUID.randomUUID(), "cdc")) {
            reader.subscribe(List.of(KafkaTopics.ALERT_ACCEPTED));
            long alertId = webhook(service);
            UUID eventId = eventId(alertId);
            awaitTask(eventId);
            boolean found = false;
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (!found && System.nanoTime() < deadline) {
                for (var record : reader.poll(Duration.ofMillis(250))) {
                    if (service.equals(record.key())) {
                        var value = mapper.readTree(record.value());
                        assertThat(value.path("eventId").asText()).isEqualTo(eventId.toString());
                        assertThat(value.path("alertId").asLong()).isEqualTo(alertId);
                        assertThat(value.path("service").asText()).isEqualTo(service);
                        assertThat(record.headers().lastHeader("id")).isNotNull();
                        found = true;
                    }
                }
            }
            assertThat(found).as("真实 Debezium 输出的业务记录").isTrue();
            assertThat(jdbc.queryForObject("select published_at is null from outbox_event where event_id=?",
                Boolean.class, eventId)).isTrue();
            assertOneTaskAndInitialProgress(eventId);
        } finally {
            cleanupRedis(service);
        }
    }

    @Test
    @Order(2)
    void connect_restart_recovers_committed_events_from_its_saved_offsets() throws Exception {
        var docker = DockerClientFactory.instance().client();
        docker.stopContainerCmd(connect.getContainerId()).withTimeout(10).exec();
        String service = "cdc-restart-" + UUID.randomUUID();
        try {
            long alertId = webhook(service);
            UUID eventId = eventId(alertId);
            Thread.sleep(1500);
            assertThat(taskCount(eventId)).isZero();
            docker.startContainerCmd(connect.getContainerId()).exec();
            // Docker 的随机发布端口在重启后可能重分配；不能继续使用 Testcontainers 的缓存端口。
            var info = docker.inspectContainerCmd(connect.getContainerId()).exec();
            connectPort = Integer.parseInt(info.getNetworkSettings().getPorts().getBindings()
                .get(ExposedPort.tcp(8083))[0].getHostPortSpec());
            await(Duration.ofSeconds(60), () -> running("opspilot-outbox-cdc"));
            awaitTask(eventId);
            assertOneTaskAndInitialProgress(eventId);
        } finally {
            cleanupRedis(service);
        }
    }

    @Test
    @Order(3)
    void rolled_back_business_transaction_has_no_cdc_event_or_diagnosis_task() {
        String service = "cdc-rollback-" + UUID.randomUUID();
        var incoming = IncomingAlert.sample(service, "test", "CdcVerification", Map.of("severity", "info"));
        AlertFingerprint fingerprint = AlertFingerprint.from(incoming);
        assertThatThrownBy(() -> transactions.execute(status -> {
            persistence.saveOrFind(fingerprint, incoming);
            throw new IllegalStateException("rollback verification");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select count(*) from alert where service=?", Long.class, service)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from outbox_event where payload->>'service'=?",
            Long.class, service)).isZero();
    }

    @Test
    @Order(4)
    void a_real_second_snapshot_replays_events_without_duplicate_tasks_or_progress() throws Exception {
        long tasks = jdbc.queryForObject("select count(*) from diagnosis_task", Long.class);
        long progress = jdbc.queryForObject("select count(*) from progress_event where event_type='DIAGNOSIS_CREATED'", Long.class);
        var replay = connectorConfig();
        // Connector 的逻辑源名也隔离，避免同名 source 的 snapshot 状态/指标互相干扰。
        replay.put("topic.prefix", "cdc_replay");
        replay.put("predicates.sourceTable.pattern", "cdc_replay\\.public\\.outbox_event");
        replay.put("slot.name", "cdc_replay_slot");
        replay.put("publication.name", "cdc_replay_publication");
        var ids = new HashSet<>(jdbc.queryForList("select event_id::text from outbox_event", String.class));
        var copies = new HashMap<String, Integer>();
        var replayOffsets = new HashMap<TopicPartition, Long>();
        try (Consumer<String, String> reader = consumers.createConsumer("snapshot-verifier-" + UUID.randomUUID(), "snapshot")) {
            reader.subscribe(List.of(KafkaTopics.ALERT_ACCEPTED));
            putConnector("cdc-replay", replay);
            await(Duration.ofSeconds(60), () -> running("cdc-replay"));
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (System.nanoTime() < deadline && !ids.stream().allMatch(id -> copies.getOrDefault(id, 0) >= 2)) {
                for (var record : reader.poll(Duration.ofMillis(250))) {
                    String id = mapper.readTree(record.value()).path("eventId").asText();
                    if (ids.contains(id)) {
                        copies.merge(id, 1, Integer::sum);
                        replayOffsets.merge(new TopicPartition(record.topic(), record.partition()), record.offset(), Math::max);
                    }
                }
            }
            String status = request("GET", "/connectors/cdc-replay/status", "").body()
                .replace(postgres.getPassword(), "[REDACTED]");
            String snapshotLog = connect.getLogs().lines().filter(line -> line.toLowerCase().contains("snapshot"))
                .reduce("", (left, right) -> left + right + "\n").replace(postgres.getPassword(), "[REDACTED]");
            assertThat(ids).as("Replay Connector status: %s; snapshot log: %s", status, snapshotLog)
                .allSatisfy(id -> assertThat(copies.getOrDefault(id, 0)).isGreaterThanOrEqualTo(2));
        }
        // 等原消费者真正确认快照重放位点，不能只看新 Connector 为 RUNNING。
        try (var admin = AdminClient.create(consumers.getConfigurationProperties())) {
            await(Duration.ofSeconds(30), () -> {
                try {
                    var committed = admin.listConsumerGroupOffsets("opspilot-diagnosis")
                        .partitionsToOffsetAndMetadata().get();
                    return replayOffsets.entrySet().stream().allMatch(entry -> committed.containsKey(entry.getKey())
                        && committed.get(entry.getKey()).offset() > entry.getValue());
                } catch (Exception exception) { return false; }
            });
        }
        assertThat(jdbc.queryForObject("select count(*) from diagnosis_task", Long.class)).isEqualTo(tasks);
        assertThat(jdbc.queryForObject("select count(*) from progress_event where event_type='DIAGNOSIS_CREATED'", Long.class))
            .isEqualTo(progress);
    }

    @Test
    @Order(5)
    void a_real_cdc_event_retries_after_progress_failure_and_commits_only_one_task() throws Exception {
        var attempts = new AtomicInteger();
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) throw new IllegalStateException("transient progress failure");
            return invocation.callRealMethod();
        }).when(progress).append(any(), eq("DIAGNOSIS_CREATED"), any());
        String service = "cdc-retry-" + UUID.randomUUID();
        try {
            UUID eventId = eventId(webhook(service));
            awaitTask(eventId);
            assertThat(attempts.get()).isGreaterThanOrEqualTo(2);
            assertOneTaskAndInitialProgress(eventId);
        } finally {
            cleanupRedis(service);
        }
    }

    private long webhook(String service) throws Exception {
        var payload = mapper.writeValueAsString(Map.of("service", service, "environment", "test",
            "rule", "CdcVerification", "labels", Map.of("severity", "info")));
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/alerts/webhook"))
            .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(202);
        return mapper.readTree(response.body()).path("data").path("alertId").asLong();
    }

    private UUID eventId(long alertId) {
        return jdbc.queryForObject("select event_id from outbox_event where aggregate_id=?", UUID.class, alertId);
    }

    private long taskCount(UUID eventId) {
        return jdbc.queryForObject("select count(*) from diagnosis_task where source_event_id=?", Long.class, eventId);
    }

    private void awaitTask(UUID eventId) throws InterruptedException {
        await(Duration.ofSeconds(30), () -> taskCount(eventId) == 1);
    }

    private void assertOneTaskAndInitialProgress(UUID eventId) {
        assertThat(taskCount(eventId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            select count(*) from progress_event p join diagnosis_task d on d.id=p.diagnosis_task_id
            where d.source_event_id=? and p.event_type='DIAGNOSIS_CREATED'
            """, Long.class, eventId)).isEqualTo(1);
    }

    private ObjectNode connectorConfig() throws Exception {
        var config = (ObjectNode) mapper.readTree(Files.readString(Path.of("deploy/cdc/connector.json")));
        // 仅替换隔离容器的连接参数，所有 SMT、表与业务消息契约使用正式配置。
        config.put("database.hostname", "postgres");
        config.put("database.port", "5432");
        config.put("database.user", postgres.getUsername());
        config.put("database.password", postgres.getPassword());
        config.put("database.dbname", postgres.getDatabaseName());
        return config;
    }

    private void putConnector(String name, ObjectNode config) throws Exception {
        config.put("name", name);
        var response = request("PUT", "/connectors/" + name + "/config", mapper.writeValueAsString(config));
        assertThat(response.statusCode()).as("Connector response: %s", response.body()
            .replace(postgres.getPassword(), "[REDACTED]")).isIn(200, 201);
    }

    private HttpResponse<String> request(String method, String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://" + connect.getHost() + ":" + connectPort + path))
            .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String state(String name) {
        try {
            return mapper.readTree(request("GET", "/connectors/" + name + "/status", "").body())
                .path("connector").path("state").asText();
        } catch (Exception exception) {
            return "UNAVAILABLE";
        }
    }

    private boolean running(String name) {
        try {
            var status = mapper.readTree(request("GET", "/connectors/" + name + "/status", "").body());
            if (!status.path("connector").path("state").asText().equals("RUNNING") || status.path("tasks").isEmpty()) return false;
            for (var task : status.path("tasks")) if (!task.path("state").asText().equals("RUNNING")) return false;
            return true;
        } catch (Exception exception) {
            return false;
        }
    }

    private void await(Duration timeout, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(200);
        }
        assertThat(condition.getAsBoolean()).as("真实 CDC 条件在期限内成立").isTrue();
    }

    private void cleanupRedis(String service) {
        var incoming = IncomingAlert.sample(service, "test", "CdcVerification", Map.of("severity", "info"));
        redis.delete("opspilot:alerts:v2:state:" + AlertFingerprint.from(incoming).value());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infrastructure {
        @Bean(destroyMethod = "close") Network cdcNetwork() { return Network.newNetwork(); }

        @Bean @ServiceConnection
        PostgreSQLContainer<?> cdcPostgres(Network network) {
            return new PostgreSQLContainer<>("pgvector/pgvector:pg17").withNetwork(network)
                .withNetworkAliases("postgres").withCommand("postgres", "-c", "wal_level=logical");
        }

        @Bean @ServiceConnection
        KafkaContainer cdcKafka(Network network) {
            return new KafkaContainer("apache/kafka:4.0.0").withNetwork(network)
                .withNetworkAliases("kafka").withListener("kafka:19092")
                .withEnv("KAFKA_HEAP_OPTS", "-Xms64m -Xmx128m")
                // 小型隔离测试仍保留 compaction，但不能让默认去重缓冲耗尽整个测试堆。
                .withEnv("KAFKA_LOG_CLEANER_DEDUPE_BUFFER_SIZE", "16777216");
        }

        @Bean(initMethod = "start", destroyMethod = "stop")
        GenericContainer<?> cdcConnect(Network network, PostgreSQLContainer<?> postgres, KafkaContainer kafka) {
            return new GenericContainer<>("quay.io/debezium/connect:3.2.4.Final").withNetwork(network)
                .dependsOn(postgres, kafka).withExposedPorts(8083)
                .withEnv("BOOTSTRAP_SERVERS", "kafka:19092").withEnv("GROUP_ID", "cdc-integration")
                .withEnv("CONFIG_STORAGE_TOPIC", "cdc-test-configs")
                .withEnv("OFFSET_STORAGE_TOPIC", "cdc-test-offsets")
                .withEnv("STATUS_STORAGE_TOPIC", "cdc-test-status")
                .withEnv("CONNECT_CONFIG_STORAGE_REPLICATION_FACTOR", "1")
                .withEnv("CONNECT_OFFSET_STORAGE_REPLICATION_FACTOR", "1")
                .withEnv("CONNECT_STATUS_STORAGE_REPLICATION_FACTOR", "1")
                .withEnv("CONNECT_PLUGIN_PATH", "/kafka/connect")
                .withEnv("CONNECT_PLUGIN_DISCOVERY", "service_load")
                .withEnv("OFFSET_FLUSH_INTERVAL_MS", "1000")
                .withEnv("HEAP_OPTS", "-Xms64m -Xmx128m")
                .waitingFor(Wait.forHttp("/connectors").forPort(8083).withStartupTimeout(Duration.ofSeconds(120)));
        }
    }
}

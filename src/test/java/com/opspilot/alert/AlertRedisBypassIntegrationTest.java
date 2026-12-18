package com.opspilot.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.alert.config.AlertSuppressionProperties;
import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertPersistenceResult;
import com.opspilot.alert.dto.AlertStatDelta;
import com.opspilot.alert.dto.AlertStatsFlushResult;
import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.service.AlertPersistenceService;
import com.opspilot.alert.service.AlertStatsFlushService;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.service.impl.AlertSuppressionServiceImpl;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.observability.support.OpsPilotMetrics;
import com.opspilot.support.TestInfrastructureConfiguration;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 真实 HTTP Webhook + PostgreSQL 17 + 原生 Redis 端到端集成测试。
 * 显式探测 DataSource.getConnection 与 JDBC 语句创建，证明 CONFIRMED / PENDING 路径对 PostgreSQL 零连接、零 SQL。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "opspilot.knowledge.index-worker.enabled=false",
        "opspilot.alert.stats-flush.enabled=false",
        "opspilot.alert.suppression.stats-key-prefix=opspilot:test:bypass:stats:"
    }
)
@Import({TestInfrastructureConfiguration.class, AlertRedisBypassIntegrationTest.SqlProbeConfiguration.class})
class AlertRedisBypassIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private SqlProbe sqlProbe;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private AlertSuppressionService alertSuppressionService;

    @Autowired
    private AlertSuppressionServiceImpl alertSuppressionServiceImpl;

    @Autowired
    private AlertSuppressionProperties suppressionProperties;

    @Autowired
    private AlertPersistenceService alertPersistenceService;

    @Autowired
    private AlertStatsFlushService alertStatsFlushService;

    @Autowired
    private AlertRepository alertRepository;

    @Autowired
    private OpsPilotMetrics metrics;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build();
    private final Set<String> createdStateKeys = new HashSet<>();

    @AfterEach
    void tearDown() {
        if (!createdStateKeys.isEmpty()) {
            redisTemplate.delete(createdStateKeys);
            createdStateKeys.clear();
        }
        redisTemplate.delete(List.of(
            suppressionProperties.statsCountsKey(),
            suppressionProperties.statsLastSeenKey(),
            suppressionProperties.statsDirtyKey()
        ));
    }

    @Test
    void confirmed_duplicate_webhooks_return_same_alert_id_with_zero_db_connections_and_zero_sql() throws Exception {
        IncomingAlert alert = uniqueAlert("zero-sql");
        AlertFingerprint fingerprint = trackFingerprint(alert);

        sqlProbe.reset();
        HttpResponse<String> first = postWebhook(alert);
        int firstConnections = sqlProbe.connectionAcquisitions();
        int firstStatements = sqlProbe.statementCreations();

        assertThat(first.statusCode()).isEqualTo(202);
        long firstAlertId = extractAlertId(first);
        assertThat(firstConnections).isGreaterThanOrEqualTo(1);
        assertThat(firstStatements).isGreaterThanOrEqualTo(2);

        // 确认缓存生效后，连续 10 次同指纹 Webhook 必须零连接、零 SQL 返回同一个 alertId。
        sqlProbe.reset();
        for (int i = 0; i < 10; i++) {
            HttpResponse<String> duplicate = postWebhook(alert);
            assertThat(duplicate.statusCode()).isEqualTo(202);
            assertThat(extractAlertId(duplicate)).isEqualTo(firstAlertId);
        }

        assertThat(sqlProbe.connectionAcquisitions()).isZero();
        assertThat(sqlProbe.statementCreations()).isZero();
        assertThat(alertCount(fingerprint)).isEqualTo(1);
        assertThat(outboxCount(firstAlertId)).isEqualTo(1);
        assertThat(occurrenceCount(firstAlertId)).isZero();
    }

    @Test
    void pending_webhook_returns_503_with_zero_sql_and_next_delivery_succeeds_after_lease_rollback() throws Exception {
        IncomingAlert alert = uniqueAlert("pending-503");
        AlertFingerprint fingerprint = trackFingerprint(alert);

        // 模拟首条请求已拿到 PENDING 租约但尚未提交 PostgreSQL。
        AlertSuppressionResult lease = alertSuppressionService.suppress(fingerprint);
        assertThat(lease.decision()).isEqualTo(AlertDecision.ACCEPTED);

        sqlProbe.reset();
        HttpResponse<String> pendingResponse = postWebhook(alert);
        int pendingConnections = sqlProbe.connectionAcquisitions();
        int pendingStatements = sqlProbe.statementCreations();

        assertThat(pendingResponse.statusCode()).isEqualTo(503);
        JsonNode pendingBody = objectMapper.readTree(pendingResponse.body());
        assertThat(pendingBody.path("code").asText()).isEqualTo("ALERT_INGESTION_PENDING");
        assertThat(pendingBody.path("message").asText()).isEqualTo("告警正在处理中，请稍后重试");
        assertThat(pendingConnections).isZero();
        assertThat(pendingStatements).isZero();
        assertThat(alertCount(fingerprint)).isZero();

        // 模拟首条写库失败并按 token 释放占位后，下一次投递正常接手并落库确认。
        assertThat(alertSuppressionService.rollback(fingerprint, lease.leaseToken())).isTrue();

        HttpResponse<String> recovered = postWebhook(alert);
        assertThat(recovered.statusCode()).isEqualTo(202);
        long alertId = extractAlertId(recovered);
        assertThat(alertCount(fingerprint)).isEqualTo(1);
        assertThat(outboxCount(alertId)).isEqualTo(1);

        // 确认后再次投递走零 SQL 旁路。
        sqlProbe.reset();
        HttpResponse<String> cached = postWebhook(alert);
        assertThat(cached.statusCode()).isEqualTo(202);
        assertThat(extractAlertId(cached)).isEqualTo(alertId);
        assertThat(sqlProbe.connectionAcquisitions()).isZero();
        assertThat(sqlProbe.statementCreations()).isZero();
    }

    @Test
    void stale_request_a_after_lease_expiry_cannot_create_duplicate_data_or_corrupt_b_confirmed_cache() throws Exception {
        IncomingAlert alert = uniqueAlert("lease-takeover");
        AlertFingerprint fingerprint = trackFingerprint(alert);

        // A 拿走租约后卡顿直至租约过期。
        AlertSuppressionResult leaseA = alertSuppressionService.suppress(fingerprint);
        assertThat(leaseA.decision()).isEqualTo(AlertDecision.ACCEPTED);
        redisTemplate.delete(alertSuppressionServiceImpl.stateKey(fingerprint));

        // B 接手并通过真实 Webhook 完成落库与 CONFIRMED 回填。
        HttpResponse<String> responseB = postWebhook(alert);
        assertThat(responseB.statusCode()).isEqualTo(202);
        long alertIdB = extractAlertId(responseB);

        // A 迟到恢复：数据库幂等返回既有 alertId 且不写新 Outbox；旧 token 既不能覆盖也不能删掉 B 的缓存。
        AlertPersistenceResult latePersistenceA = alertPersistenceService.saveOrFind(fingerprint, alert);
        assertThat(latePersistenceA.created()).isFalse();
        assertThat(latePersistenceA.alertId()).isEqualTo(alertIdB);
        assertThat(alertSuppressionService.confirm(fingerprint, leaseA.leaseToken(), 999_999L)).isFalse();
        assertThat(alertSuppressionService.rollback(fingerprint, leaseA.leaseToken())).isFalse();

        assertThat(alertCount(fingerprint)).isEqualTo(1);
        assertThat(outboxCount(alertIdB)).isEqualTo(1);

        // 后续请求 C 仍零 SQL 拿到 B 确认的 alertId。
        sqlProbe.reset();
        HttpResponse<String> responseC = postWebhook(alert);
        assertThat(responseC.statusCode()).isEqualTo(202);
        assertThat(extractAlertId(responseC)).isEqualTo(alertIdB);
        assertThat(sqlProbe.connectionAcquisitions()).isZero();
        assertThat(sqlProbe.statementCreations()).isZero();
    }

    @Test
    void missing_redis_cache_after_db_commit_rebuilds_confirmed_cache_without_duplicate_outbox() throws Exception {
        IncomingAlert alert = uniqueAlert("backfill-recovery");
        AlertFingerprint fingerprint = trackFingerprint(alert);

        // 模拟 A 已提交 PostgreSQL（含首次 Outbox），但回填 Redis 失败且短租约随后到期。
        AlertPersistenceResult committed = alertPersistenceService.saveOrFind(fingerprint, alert);
        assertThat(committed.created()).isTrue();
        assertThat(outboxCount(committed.alertId())).isEqualTo(1);

        // 下一条投递通过一次幂等查建取回已有 alertId 并重建 CONFIRMED 缓存，不新增 Outbox。
        HttpResponse<String> rebuild = postWebhook(alert);
        assertThat(rebuild.statusCode()).isEqualTo(202);
        assertThat(extractAlertId(rebuild)).isEqualTo(committed.alertId());
        assertThat(alertCount(fingerprint)).isEqualTo(1);
        assertThat(outboxCount(committed.alertId())).isEqualTo(1);

        // 缓存重建完成后，后续重复投递恢复零连接、零 SQL。
        sqlProbe.reset();
        HttpResponse<String> cached = postWebhook(alert);
        assertThat(cached.statusCode()).isEqualTo(202);
        assertThat(extractAlertId(cached)).isEqualTo(committed.alertId());
        assertThat(sqlProbe.connectionAcquisitions()).isZero();
        assertThat(sqlProbe.statementCreations()).isZero();
    }

    @Test
    void expired_confirmed_window_reuses_original_alert_id_without_new_outbox_and_restores_zero_sql() throws Exception {
        IncomingAlert alert = uniqueAlert("window-expiry");
        AlertFingerprint fingerprint = trackFingerprint(alert);

        HttpResponse<String> first = postWebhook(alert);
        assertThat(first.statusCode()).isEqualTo(202);
        long originalId = extractAlertId(first);
        assertThat(outboxCount(originalId)).isEqualTo(1);

        // 模拟 5 分钟确认缓存到期。
        redisTemplate.delete(alertSuppressionServiceImpl.stateKey(fingerprint));

        HttpResponse<String> afterExpiry = postWebhook(alert);
        assertThat(afterExpiry.statusCode()).isEqualTo(202);
        assertThat(extractAlertId(afterExpiry)).isEqualTo(originalId);
        assertThat(alertCount(fingerprint)).isEqualTo(1);
        assertThat(outboxCount(originalId)).isEqualTo(1);

        // 新一轮 5 分钟缓存已建立，后续请求再次零 SQL 命中。
        sqlProbe.reset();
        HttpResponse<String> nextHit = postWebhook(alert);
        assertThat(nextHit.statusCode()).isEqualTo(202);
        assertThat(extractAlertId(nextHit)).isEqualTo(originalId);
        assertThat(sqlProbe.connectionAcquisitions()).isZero();
        assertThat(sqlProbe.statementCreations()).isZero();
    }

    @Test
    void concurrent_http_stampede_returns_only_202_with_same_id_or_503_and_creates_one_alert_and_one_outbox() throws Exception {
        int concurrency = 16;
        IncomingAlert alert = uniqueAlert("http-stampede");
        AlertFingerprint fingerprint = trackFingerprint(alert);

        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HttpResponse<String>>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(concurrency)) {
            for (int i = 0; i < concurrency; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    return postWebhook(alert);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            Set<Long> acceptedAlertIds = new HashSet<>();
            int acceptedCount = 0;
            int pendingCount = 0;
            for (Future<HttpResponse<String>> future : futures) {
                HttpResponse<String> response = future.get(20, TimeUnit.SECONDS);
                if (response.statusCode() == 202) {
                    acceptedCount++;
                    acceptedAlertIds.add(extractAlertId(response));
                } else {
                    assertThat(response.statusCode()).isEqualTo(503);
                    JsonNode body = objectMapper.readTree(response.body());
                    assertThat(body.path("code").asText()).isEqualTo("ALERT_INGESTION_PENDING");
                    pendingCount++;
                }
            }

            assertThat(acceptedCount).isGreaterThanOrEqualTo(1);
            assertThat(acceptedCount + pendingCount).isEqualTo(concurrency);
            assertThat(acceptedAlertIds).hasSize(1);

            long alertId = acceptedAlertIds.iterator().next();
            assertThat(alertCount(fingerprint)).isEqualTo(1);
            assertThat(outboxCount(alertId)).isEqualTo(1);
            assertThat(occurrenceCount(alertId)).isZero();

            // 风暴结束后缓存已确认，后续 5 次全部零连接、零 SQL 返回同一 alertId。
            sqlProbe.reset();
            for (int i = 0; i < 5; i++) {
                HttpResponse<String> followUp = postWebhook(alert);
                assertThat(followUp.statusCode()).isEqualTo(202);
                assertThat(extractAlertId(followUp)).isEqualTo(alertId);
            }
            assertThat(sqlProbe.connectionAcquisitions()).isZero();
            assertThat(sqlProbe.statementCreations()).isZero();
        }
    }

    @Test
    void async_stats_flush_merges_confirmed_duplicates_and_cache_rebuilds_without_blocking_webhook_connections() throws Exception {
        IncomingAlert alert = uniqueAlert("async-stats");
        AlertFingerprint fingerprint = trackFingerprint(alert);

        HttpResponse<String> first = postWebhook(alert);
        assertThat(first.statusCode()).isEqualTo(202);
        long alertId = extractAlertId(first);
        Instant initialLastSeen = alertLastSeenAt(alertId);

        Thread.sleep(25);
        sqlProbe.reset();
        for (int i = 0; i < 6; i++) {
            HttpResponse<String> dup = postWebhook(alert);
            assertThat(dup.statusCode()).isEqualTo(202);
            assertThat(extractAlertId(dup)).isEqualTo(alertId);
        }
        // 已确认重复请求必须完全零数据库连接、零 SQL；此时数据库主表尚未被同步更新。
        assertThat(sqlProbe.connectionAcquisitions()).isZero();
        assertThat(sqlProbe.statementCreations()).isZero();
        assertThat(alertOccurrenceCountColumn(alertId)).isEqualTo(1L);

        // 即使 5 分钟状态 key 在刷库前到期，待刷库统计独立保留；且重新查建命中既有告警也计一次重复。
        redisTemplate.delete(alertSuppressionServiceImpl.stateKey(fingerprint));
        Thread.sleep(25);
        HttpResponse<String> rebuild = postWebhook(alert);
        assertThat(rebuild.statusCode()).isEqualTo(202);
        assertThat(extractAlertId(rebuild)).isEqualTo(alertId);
        assertThat(outboxCount(alertId)).isEqualTo(1);

        // 后台任务独立触发小批次合并更新：1(首条) + 6(已确认重复) + 1(过期重建) = 8。
        sqlProbe.reset();
        AlertStatsFlushResult flushed = alertStatsFlushService.flushPending();
        assertThat(flushed.failed()).isFalse();
        assertThat(flushed.batchesFlushed()).isEqualTo(1);
        assertThat(flushed.alertsUpdated()).isEqualTo(1);
        assertThat(flushed.totalDelta()).isEqualTo(7L);
        assertThat(sqlProbe.connectionAcquisitions()).isEqualTo(1);
        assertThat(sqlProbe.statementCreations()).isEqualTo(1);

        assertThat(alertOccurrenceCountColumn(alertId)).isEqualTo(8L);
        Instant flushedLastSeen = alertLastSeenAt(alertId);
        assertThat(flushedLastSeen).isAfterOrEqualTo(initialLastSeen);
        assertThat(occurrenceCount(alertId)).isZero();
        assertThat(metrics.registry().find("opspilot_alert_stats_pending").gauge().value()).isZero();

        // 验证数据库 GREATEST 保证 last_seen_at 单调不回退（即便收到旧时间戳批次）。
        Instant muchOlder = initialLastSeen.minusSeconds(3600);
        alertRepository.batchIncrementOccurrenceStats(List.of(new AlertStatDelta(alertId, 2L, muchOlder)));
        assertThat(alertOccurrenceCountColumn(alertId)).isEqualTo(10L);
        assertThat(alertLastSeenAt(alertId)).isEqualTo(flushedLastSeen);
    }

    @Test
    void async_stats_flush_updates_multiple_alerts_in_batch_and_excludes_pending_503() throws Exception {
        IncomingAlert a1 = uniqueAlert("batch-a1");
        IncomingAlert a2 = uniqueAlert("batch-a2");
        IncomingAlert pendingOnly = uniqueAlert("batch-pending");
        trackFingerprint(a1);
        trackFingerprint(a2);
        AlertFingerprint pendingFp = trackFingerprint(pendingOnly);

        long id1 = extractAlertId(postWebhook(a1));
        long id2 = extractAlertId(postWebhook(a2));
        for (int i = 0; i < 3; i++) {
            assertThat(postWebhook(a1).statusCode()).isEqualTo(202);
        }
        for (int i = 0; i < 5; i++) {
            assertThat(postWebhook(a2).statusCode()).isEqualTo(202);
        }

        // PENDING 503 不得进入统计。
        AlertSuppressionResult lease = alertSuppressionService.suppress(pendingFp);
        assertThat(postWebhook(pendingOnly).statusCode()).isEqualTo(503);
        alertSuppressionService.rollback(pendingFp, lease.leaseToken());

        AlertStatsFlushResult flushed = alertStatsFlushService.flushPending();
        assertThat(flushed.failed()).isFalse();
        assertThat(flushed.alertsUpdated()).isEqualTo(2);
        assertThat(flushed.totalDelta()).isEqualTo(8L);
        assertThat(alertOccurrenceCountColumn(id1)).isEqualTo(4L);
        assertThat(alertOccurrenceCountColumn(id2)).isEqualTo(6L);
    }

    @Test
    void flush_database_failure_is_observable_accepts_undercount_and_keeps_confirmed_webhook_202_available() throws Exception {
        IncomingAlert alert = uniqueAlert("flush-fail");
        trackFingerprint(alert);

        long alertId = extractAlertId(postWebhook(alert));
        for (int i = 0; i < 4; i++) {
            assertThat(postWebhook(alert).statusCode()).isEqualTo(202);
        }

        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        installAlertUpdateFailureTrigger(suffix, alertId);
        double beforeFailures = flushPersistFailureCount();
        try {
            AlertStatsFlushResult failedFlush = alertStatsFlushService.flushPending();
            assertThat(failedFlush.failed()).isTrue();
            assertThat(flushPersistFailureCount()).isGreaterThan(beforeFailures);
            // 原子取走后刷库失败，首版接受该批少计、不重塞回 Redis，避免未知提交结果重复累加。
            assertThat(alertOccurrenceCountColumn(alertId)).isEqualTo(1L);

            // 统计刷库故障期间，已确认 Webhook 必须继续零 SQL 返回 202。
            sqlProbe.reset();
            HttpResponse<String> stillOk = postWebhook(alert);
            assertThat(stillOk.statusCode()).isEqualTo(202);
            assertThat(extractAlertId(stillOk)).isEqualTo(alertId);
            assertThat(sqlProbe.connectionAcquisitions()).isZero();
            assertThat(sqlProbe.statementCreations()).isZero();
        } finally {
            dropAlertUpdateFailureTrigger(suffix);
        }

        // 数据库恢复后，故障期间及之后新产生的 1 次重复可以正常刷库成功（1 + 1 = 2）。
        AlertStatsFlushResult recoveredFlush = alertStatsFlushService.flushPending();
        assertThat(recoveredFlush.failed()).isFalse();
        assertThat(recoveredFlush.totalDelta()).isEqualTo(1L);
        assertThat(alertOccurrenceCountColumn(alertId)).isEqualTo(2L);
    }

    private IncomingAlert uniqueAlert(String prefix) {
        return IncomingAlert.sample(
            "bypass-" + prefix + "-" + UUID.randomUUID(),
            "prod",
            "HighLatency",
            Map.of("zone", "cn-a", "severity", "warning")
        );
    }

    private AlertFingerprint trackFingerprint(IncomingAlert alert) {
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        createdStateKeys.add(alertSuppressionServiceImpl.stateKey(fingerprint));
        return fingerprint;
    }

    private HttpResponse<String> postWebhook(IncomingAlert alert) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of(
            "service", alert.service(),
            "environment", alert.environment(),
            "rule", alert.rule(),
            "labels", alert.labels()
        ));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/alerts/webhook"))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload))
            .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private long extractAlertId(HttpResponse<String> response) throws Exception {
        JsonNode root = objectMapper.readTree(response.body());
        assertThat(root.path("code").asText()).isEqualTo("SUCCESS");
        return root.path("data").path("alertId").asLong();
    }

    private int alertCount(AlertFingerprint fingerprint) {
        Integer count = jdbcTemplate.queryForObject(
            "select count(*) from alert where fingerprint = ?",
            Integer.class,
            fingerprint.value()
        );
        return count == null ? 0 : count;
    }

    private int outboxCount(long alertId) {
        Integer count = jdbcTemplate.queryForObject(
            "select count(*) from outbox_event where aggregate_id = ?",
            Integer.class,
            alertId
        );
        return count == null ? 0 : count;
    }

    private int occurrenceCount(long alertId) {
        Integer count = jdbcTemplate.queryForObject(
            "select count(*) from alert_occurrence where alert_id = ?",
            Integer.class,
            alertId
        );
        return count == null ? 0 : count;
    }

    private long alertOccurrenceCountColumn(long alertId) {
        Long count = jdbcTemplate.queryForObject(
            "select occurrence_count from alert where id = ?",
            Long.class,
            alertId
        );
        return count == null ? 0L : count;
    }

    private Instant alertLastSeenAt(long alertId) {
        Timestamp timestamp = jdbcTemplate.queryForObject(
            "select last_seen_at from alert where id = ?",
            Timestamp.class,
            alertId
        );
        assertThat(timestamp).isNotNull();
        return timestamp.toInstant();
    }

    private double flushPersistFailureCount() {
        return metrics.registry().find("opspilot_alert_stats_flush_failures")
            .tag("stage", "persist")
            .counters()
            .stream()
            .mapToDouble(counter -> counter.count())
            .sum();
    }

    private void installAlertUpdateFailureTrigger(String suffix, long alertId) {
        jdbcTemplate.execute("""
            CREATE OR REPLACE FUNCTION fn_test_alert_update_fail_%s() RETURNS trigger AS $$
            BEGIN
                IF NEW.id = %d THEN
                    RAISE EXCEPTION 'simulated stats flush update failure for alert %%', NEW.id;
                END IF;
                RETURN NEW;
            END;
            $$ LANGUAGE plpgsql;
            """.formatted(suffix, alertId));
        jdbcTemplate.execute("""
            CREATE TRIGGER trg_test_alert_update_fail_%s
            BEFORE UPDATE ON alert
            FOR EACH ROW
            EXECUTE FUNCTION fn_test_alert_update_fail_%s();
            """.formatted(suffix, suffix));
    }

    private void dropAlertUpdateFailureTrigger(String suffix) {
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_test_alert_update_fail_" + suffix + " ON alert");
        jdbcTemplate.execute("DROP FUNCTION IF EXISTS fn_test_alert_update_fail_" + suffix + "()");
    }

    static final class SqlProbe {

        private final AtomicInteger connectionAcquisitions = new AtomicInteger();
        private final AtomicInteger statementCreations = new AtomicInteger();

        void reset() {
            connectionAcquisitions.set(0);
            statementCreations.set(0);
        }

        void onConnectionAcquired() {
            connectionAcquisitions.incrementAndGet();
        }

        void onStatementCreated() {
            statementCreations.incrementAndGet();
        }

        int connectionAcquisitions() {
            return connectionAcquisitions.get();
        }

        int statementCreations() {
            return statementCreations.get();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class SqlProbeConfiguration {

        @Bean
        SqlProbe sqlProbe() {
            return new SqlProbe();
        }

        @Bean
        static BeanPostProcessor dataSourceProbePostProcessor(SqlProbe probe) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                    if (!(bean instanceof DataSource delegate)) {
                        return bean;
                    }
                    return Proxy.newProxyInstance(
                        DataSource.class.getClassLoader(),
                        new Class<?>[]{DataSource.class},
                        (proxy, method, args) -> {
                            Object result = method.invoke(delegate, args);
                            if ("getConnection".equals(method.getName()) && result instanceof Connection connection) {
                                probe.onConnectionAcquired();
                                return wrapConnection(connection, probe);
                            }
                            return result;
                        }
                    );
                }
            };
        }

        private static Connection wrapConnection(Connection delegate, SqlProbe probe) {
            return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("prepareStatement".equals(name) || "createStatement".equals(name) || "prepareCall".equals(name)) {
                        probe.onStatementCreated();
                    }
                    return method.invoke(delegate, args);
                }
            );
        }
    }
}

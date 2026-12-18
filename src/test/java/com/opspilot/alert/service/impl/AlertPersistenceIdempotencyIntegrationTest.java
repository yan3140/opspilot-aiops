package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.opspilot.alert.dto.AlertPersistenceResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.service.AlertPersistenceService;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.support.TestInfrastructureConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 真实 PostgreSQL 17 下的告警持久化幂等与事务一致性集成测试。
 * 复用 TestInfrastructureConfiguration 以共享测试容器，不重复启动额外容器实例。
 */
@SpringBootTest
@Import(TestInfrastructureConfiguration.class)
class AlertPersistenceIdempotencyIntegrationTest {

    @Autowired
    private AlertPersistenceService alertPersistenceService;

    @Autowired
    private AlertRepository alertRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSource dataSource;

    @Test
    void first_save_or_find_persists_alert_jsonb_labels_and_single_outbox_event() {
        String service = uniqueService("first-insert");
        IncomingAlert alert = IncomingAlert.sample(
            service,
            "prod",
            "HighLatency",
            Map.of(
                "cluster", "cn-prod-1",
                "zone", "cn-a",
                "severity", "critical",
                "summary", "支付接口\"超时\"\\异常"
            )
        );
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);

        AlertPersistenceResult result = alertPersistenceService.saveOrFind(fingerprint, alert);

        assertThat(result.created()).isTrue();
        assertThat(result.alertId()).isPositive();

        AlertEntity persisted = alertRepository.selectByFingerprint(fingerprint.value()).orElseThrow();
        assertThat(persisted.id()).isEqualTo(result.alertId());
        assertThat(persisted.service()).isEqualTo(service);
        assertThat(persisted.environment()).isEqualTo("prod");
        assertThat(persisted.ruleName()).isEqualTo("HighLatency");
        assertThat(persisted.occurrenceCount()).isEqualTo(1L);
        assertThat(persisted.createdAt()).isNotNull();
        assertThat(persisted.lastSeenAt()).isEqualTo(persisted.createdAt());
        assertThat(persisted.labels())
            .containsEntry("cluster", "cn-prod-1")
            .containsEntry("summary", "支付接口\"超时\"\\异常");

        assertThat(outboxCountByAlertId(result.alertId())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "select event_type from outbox_event where aggregate_id = ?",
            String.class,
            result.alertId()
        )).isEqualTo("alert.accepted.v1");
        assertThat(jdbcTemplate.queryForObject(
            "select (payload->>'alertId')::bigint from outbox_event where aggregate_id = ?",
            Long.class,
            result.alertId()
        )).isEqualTo(result.alertId());
        assertThat(jdbcTemplate.queryForObject(
            "select payload->>'service' from outbox_event where aggregate_id = ?",
            String.class,
            result.alertId()
        )).isEqualTo(service);
        assertThat(occurrenceCountByAlertId(result.alertId())).isZero();
    }

    @Test
    void first_save_or_find_handles_empty_labels_cleanly() {
        String service = uniqueService("empty-labels");
        IncomingAlert alert = IncomingAlert.sample(service, "staging", "DiskFull", Map.of());
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);

        AlertPersistenceResult result = alertPersistenceService.saveOrFind(fingerprint, alert);

        assertThat(result.created()).isTrue();
        AlertEntity persisted = alertRepository.selectByFingerprint(fingerprint.value()).orElseThrow();
        assertThat(persisted.labels()).isEmpty();
        assertThat(outboxCountByAlertId(result.alertId())).isEqualTo(1);
    }

    @Test
    void repeated_save_or_find_with_same_fingerprint_returns_existing_id_without_duplicate_outbox() {
        String service = uniqueService("cache-rebuild");
        IncomingAlert first = IncomingAlert.sample(
            service,
            "prod",
            "HighLatency",
            Map.of("zone", "cn-a", "severity", "warning", "pod", "checkout-pod-1")
        );
        IncomingAlert secondWithDifferentVolatileLabel = IncomingAlert.sample(
            service,
            "prod",
            "HighLatency",
            Map.of("zone", "cn-a", "severity", "warning", "pod", "checkout-pod-2")
        );
        AlertFingerprint fingerprint = AlertFingerprint.from(first);
        assertThat(AlertFingerprint.from(secondWithDifferentVolatileLabel)).isEqualTo(fingerprint);

        AlertPersistenceResult firstResult = alertPersistenceService.saveOrFind(fingerprint, first);
        AlertPersistenceResult secondResult = alertPersistenceService.saveOrFind(
            fingerprint,
            secondWithDifferentVolatileLabel
        );

        assertThat(firstResult.created()).isTrue();
        assertThat(secondResult.created()).isFalse();
        assertThat(secondResult.alertId()).isEqualTo(firstResult.alertId());
        assertThat(alertCountByFingerprint(fingerprint)).isEqualTo(1);
        assertThat(outboxCountByAlertId(firstResult.alertId())).isEqualTo(1);
        assertThat(occurrenceCountByAlertId(firstResult.alertId())).isZero();
        AlertEntity persisted = alertRepository.selectByFingerprint(fingerprint.value()).orElseThrow();
        assertThat(persisted.occurrenceCount()).isEqualTo(1L);
        assertThat(persisted.labels()).containsEntry("pod", "checkout-pod-1");
    }

    @Test
    void outbox_insert_failure_rolls_back_alert_and_allows_subsequent_retry_to_succeed() {
        String service = uniqueService("outbox-rollback");
        IncomingAlert alert = IncomingAlert.sample(service, "prod", "HighErrorRate", Map.of("zone", "cn-a"));
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        String suffix = sqlIdentifierSuffix();

        installOutboxTrigger(suffix, service, null, true);
        try {
            assertThatThrownBy(() -> alertPersistenceService.saveOrFind(fingerprint, alert))
                .isInstanceOf(DataAccessException.class);

            assertThat(alertCountByFingerprint(fingerprint)).isZero();
            assertThat(outboxCountByService(service)).isZero();
        } finally {
            dropOutboxTrigger(suffix);
        }

        AlertPersistenceResult retried = alertPersistenceService.saveOrFind(fingerprint, alert);
        assertThat(retried.created()).isTrue();
        assertThat(alertCountByFingerprint(fingerprint)).isEqualTo(1);
        assertThat(outboxCountByAlertId(retried.alertId())).isEqualTo(1);
    }

    @Test
    void concurrent_stampede_with_same_fingerprint_inserts_only_one_alert_and_one_outbox() throws Exception {
        int concurrency = 16;
        String service = uniqueService("stampede");
        IncomingAlert alert = IncomingAlert.sample(service, "prod", "HighLatency", Map.of("zone", "cn-a"));
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);

        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<AlertPersistenceResult>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(concurrency)) {
            for (int i = 0; i < concurrency; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    IncomingAlert perThreadAlert = IncomingAlert.sample(
                        service,
                        "prod",
                        "HighLatency",
                        Map.of("zone", "cn-a", "pod", "pod-" + index)
                    );
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    return alertPersistenceService.saveOrFind(fingerprint, perThreadAlert);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<AlertPersistenceResult> results = new ArrayList<>();
            for (Future<AlertPersistenceResult> future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }

            long createdCount = results.stream().filter(AlertPersistenceResult::created).count();
            Set<Long> distinctAlertIds = results.stream().map(AlertPersistenceResult::alertId).collect(java.util.stream.Collectors.toSet());

            assertThat(createdCount).isEqualTo(1L);
            assertThat(distinctAlertIds).hasSize(1);
            Long alertId = distinctAlertIds.iterator().next();
            assertThat(alertCountByFingerprint(fingerprint)).isEqualTo(1);
            assertThat(outboxCountByAlertId(alertId)).isEqualTo(1);
            assertThat(occurrenceCountByAlertId(alertId)).isZero();
            assertThat(jdbcTemplate.queryForObject(
                "select occurrence_count from alert where id = ?",
                Long.class,
                alertId
            )).isEqualTo(1L);
        }
    }

    @Test
    void overlapping_transaction_waits_for_uncommitted_insert_and_sees_committed_id_under_read_committed() throws Exception {
        String service = uniqueService("overlap-commit");
        IncomingAlert alert = IncomingAlert.sample(service, "prod", "HighLatency", Map.of("zone", "cn-a"));
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        String suffix = sqlIdentifierSuffix();
        long lockKey = randomAdvisoryLockKey();

        installOutboxTrigger(suffix, service, lockKey, false);
        try (Connection lockHolder = dataSource.getConnection();
             ExecutorService pool = Executors.newFixedThreadPool(2)) {
            lockHolder.setAutoCommit(true);
            acquireAdvisoryLock(lockHolder, lockKey);

            Future<AlertPersistenceResult> txA = pool.submit(() -> alertPersistenceService.saveOrFind(fingerprint, alert));
            await(Duration.ofSeconds(10), () -> isSessionWaitingForAdvisoryLock(lockKey));

            Future<AlertPersistenceResult> txB = pool.submit(() -> alertPersistenceService.saveOrFind(fingerprint, alert));
            await(Duration.ofSeconds(10), () -> isSessionWaitingOnTransactionLock());

            releaseAdvisoryLock(lockHolder, lockKey);

            AlertPersistenceResult resultA = txA.get(15, TimeUnit.SECONDS);
            AlertPersistenceResult resultB = txB.get(15, TimeUnit.SECONDS);

            assertThat(resultA.created()).isTrue();
            assertThat(resultB.created()).isFalse();
            assertThat(resultB.alertId()).isEqualTo(resultA.alertId());
            assertThat(alertCountByFingerprint(fingerprint)).isEqualTo(1);
            assertThat(outboxCountByAlertId(resultA.alertId())).isEqualTo(1);
            assertThat(occurrenceCountByAlertId(resultA.alertId())).isZero();
        } finally {
            dropOutboxTrigger(suffix);
        }
    }

    @Test
    void overlapping_transaction_takes_over_and_inserts_alert_when_first_transaction_rolls_back() throws Exception {
        String service = uniqueService("overlap-rollback");
        IncomingAlert alert = IncomingAlert.sample(service, "prod", "HighLatency", Map.of("zone", "cn-a"));
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        String suffix = sqlIdentifierSuffix();
        long lockKey = randomAdvisoryLockKey();

        installOutboxTrigger(suffix, service, lockKey, true, true);
        try (Connection lockHolder = dataSource.getConnection();
             ExecutorService pool = Executors.newFixedThreadPool(2)) {
            lockHolder.setAutoCommit(true);
            acquireAdvisoryLock(lockHolder, lockKey);

            Future<AlertPersistenceResult> txA = pool.submit(() -> alertPersistenceService.saveOrFind(fingerprint, alert));
            await(Duration.ofSeconds(10), () -> isSessionWaitingForAdvisoryLock(lockKey));

            Future<AlertPersistenceResult> txB = pool.submit(() -> alertPersistenceService.saveOrFind(fingerprint, alert));
            await(Duration.ofSeconds(10), () -> isSessionWaitingOnTransactionLock());

            // 序列 nextval 非事务回滚，Tx A 放行后抛错回滚；Tx B 接手后 nextval=2 不再触发故障。
            releaseAdvisoryLock(lockHolder, lockKey);

            assertThatThrownBy(() -> txA.get(15, TimeUnit.SECONDS))
                .hasCauseInstanceOf(DataAccessException.class);

            AlertPersistenceResult resultB = txB.get(15, TimeUnit.SECONDS);
            assertThat(resultB.created()).isTrue();
            assertThat(alertCountByFingerprint(fingerprint)).isEqualTo(1);
            assertThat(outboxCountByAlertId(resultB.alertId())).isEqualTo(1);
            assertThat(outboxCountByService(service)).isEqualTo(1);
        } finally {
            dropOutboxTrigger(suffix);
        }
    }

    @Test
    void distinct_fingerprints_persist_independently_in_parallel() throws Exception {
        int count = 8;
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<AlertPersistenceResult>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(count)) {
            for (int i = 0; i < count; i++) {
                String service = uniqueService("distinct-" + i);
                IncomingAlert alert = IncomingAlert.sample(service, "prod", "HighCpu", Map.of("zone", "cn-" + i));
                AlertFingerprint fingerprint = AlertFingerprint.from(alert);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    return alertPersistenceService.saveOrFind(fingerprint, alert);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<AlertPersistenceResult> results = new ArrayList<>();
            for (Future<AlertPersistenceResult> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }

            assertThat(results).allSatisfy(result -> assertThat(result.created()).isTrue());
            assertThat(results.stream().map(AlertPersistenceResult::alertId).distinct()).hasSize(count);
            for (AlertPersistenceResult result : results) {
                assertThat(outboxCountByAlertId(result.alertId())).isEqualTo(1);
            }
        }
    }

    private void installOutboxTrigger(String suffix, String targetService, Long advisoryLockKey, boolean raiseError) {
        installOutboxTrigger(suffix, targetService, advisoryLockKey, raiseError, false);
    }

    private void installOutboxTrigger(
        String suffix,
        String targetService,
        Long advisoryLockKey,
        boolean raiseError,
        boolean onlyFirstAttempt
    ) {
        if (onlyFirstAttempt) {
            jdbcTemplate.execute("CREATE SEQUENCE seq_test_outbox_" + suffix);
        }
        String waitSql = advisoryLockKey == null
            ? ""
            : "PERFORM pg_advisory_lock(" + advisoryLockKey + "); PERFORM pg_advisory_unlock(" + advisoryLockKey + ");";
        String errorSql = raiseError
            ? "RAISE EXCEPTION 'simulated outbox insert failure for %', NEW.payload->>'service';"
            : "";
        String conditionSql = onlyFirstAttempt
            ? "NEW.payload->>'service' = '" + targetService.replace("'", "''")
                + "' AND nextval('seq_test_outbox_" + suffix + "') = 1"
            : "NEW.payload->>'service' = '" + targetService.replace("'", "''") + "'";
        jdbcTemplate.execute("""
            CREATE OR REPLACE FUNCTION fn_test_outbox_%s() RETURNS trigger AS $$
            BEGIN
                IF %s THEN
                    %s
                    %s
                END IF;
                RETURN NEW;
            END;
            $$ LANGUAGE plpgsql;
            """.formatted(suffix, conditionSql, waitSql, errorSql));
        jdbcTemplate.execute("""
            CREATE TRIGGER trg_test_outbox_%s
            BEFORE INSERT ON outbox_event
            FOR EACH ROW
            EXECUTE FUNCTION fn_test_outbox_%s();
            """.formatted(suffix, suffix));
    }

    private void dropOutboxTrigger(String suffix) {
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_test_outbox_" + suffix + " ON outbox_event");
        jdbcTemplate.execute("DROP FUNCTION IF EXISTS fn_test_outbox_" + suffix + "()");
        jdbcTemplate.execute("DROP SEQUENCE IF EXISTS seq_test_outbox_" + suffix);
    }

    private void acquireAdvisoryLock(Connection connection, long lockKey) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_lock(?)")) {
            statement.setLong(1, lockKey);
            try (ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
            }
        }
    }

    private void releaseAdvisoryLock(Connection connection, long lockKey) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_unlock(?)")) {
            statement.setLong(1, lockKey);
            try (ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBoolean(1)).isTrue();
            }
        }
    }

    private boolean isSessionWaitingForAdvisoryLock(long lockKey) {
        Integer waiting = jdbcTemplate.queryForObject(
            """
            SELECT count(*)
            FROM pg_locks
            WHERE locktype = 'advisory'
              AND objsubid = 1
              AND NOT granted
              AND classid = 0
              AND objid = ?
            """,
            Integer.class,
            lockKey
        );
        return waiting != null && waiting >= 1;
    }

    private boolean isSessionWaitingOnTransactionLock() {
        Integer waiting = jdbcTemplate.queryForObject(
            """
            SELECT count(*)
            FROM pg_stat_activity
            WHERE state = 'active'
              AND wait_event_type = 'Lock'
              AND wait_event = 'transactionid'
              AND query ILIKE '%INSERT INTO alert%'
            """,
            Integer.class
        );
        return waiting != null && waiting >= 1;
    }

    private void await(Duration timeout, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        assertThat(condition.getAsBoolean()).as("条件未在预期时间内满足").isTrue();
    }

    private int alertCountByFingerprint(AlertFingerprint fingerprint) {
        Integer count = jdbcTemplate.queryForObject(
            "select count(*) from alert where fingerprint = ?",
            Integer.class,
            fingerprint.value()
        );
        return count == null ? 0 : count;
    }

    private int outboxCountByAlertId(Long alertId) {
        Integer count = jdbcTemplate.queryForObject(
            "select count(*) from outbox_event where aggregate_id = ?",
            Integer.class,
            alertId
        );
        return count == null ? 0 : count;
    }

    private int outboxCountByService(String service) {
        Integer count = jdbcTemplate.queryForObject(
            "select count(*) from outbox_event where payload->>'service' = ?",
            Integer.class,
            service
        );
        return count == null ? 0 : count;
    }

    private int occurrenceCountByAlertId(Long alertId) {
        Integer count = jdbcTemplate.queryForObject(
            "select count(*) from alert_occurrence where alert_id = ?",
            Integer.class,
            alertId
        );
        return count == null ? 0 : count;
    }

    private static String uniqueService(String prefix) {
        return "stage1-" + prefix + "-" + UUID.randomUUID();
    }

    private static String sqlIdentifierSuffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static long randomAdvisoryLockKey() {
        return ThreadLocalRandom.current().nextLong(1_000_000L, 2_000_000_000L);
    }
}

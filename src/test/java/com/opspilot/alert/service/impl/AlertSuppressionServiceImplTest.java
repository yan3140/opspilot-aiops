package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.alert.config.AlertSuppressionProperties;
import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.support.AlertFingerprint;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 真实原生 Redis 下的三脚本状态机集成测试；仅删除本测试创建的精确 key，禁止 FLUSHALL。 */
class AlertSuppressionServiceImplTest {

    private static final Instant FIXED_TIME = Instant.parse("2026-07-18T15:00:00Z");
    private static final long FIXED_EPOCH_SECOND = FIXED_TIME.getEpochSecond();

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redisTemplate;
    private final Set<String> testKeys = new HashSet<>();
    private String testRunId;
    private String rateKeyPrefix;
    private String stateKeyPrefix;
    private String statsKeyPrefix;

    @BeforeEach
    void setUp() throws IOException {
        RedisStandaloneConfiguration configuration = nativeRedisConfiguration();
        connectionFactory = new LettuceConnectionFactory(configuration);
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();
        testRunId = UUID.randomUUID().toString();
        rateKeyPrefix = "opspilot:test:" + testRunId + ":rate:";
        stateKeyPrefix = "opspilot:test:" + testRunId + ":state:";
        statsKeyPrefix = "opspilot:test:" + testRunId + ":stats:";
        testKeys.add(rateKeyPrefix + FIXED_EPOCH_SECOND);
        testKeys.add(statsKeyPrefix + "counts");
        testKeys.add(statsKeyPrefix + "last_seen");
        testKeys.add(statsKeyPrefix + "dirty");
    }

    @AfterEach
    void tearDown() {
        // 原生 Redis 可能承载开发数据，只删除本测试创建的精确 key，禁止 FLUSHALL。
        if (!testKeys.isEmpty()) {
            redisTemplate.delete(testKeys);
        }
        connectionFactory.destroy();
    }

    @Test
    void first_request_creates_pending_hash_with_token_and_short_lease_and_blocks_concurrent_peer_as_pending() {
        AlertSuppressionServiceImpl service = createService(10, Duration.ofSeconds(15), Duration.ofMinutes(5));
        AlertFingerprint fingerprint = fingerprintFor("checkout", "HighLatency");
        String stateKey = service.stateKey(fingerprint);

        AlertSuppressionResult first = service.suppress(fingerprint);
        assertThat(first.decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(first.leaseToken()).isNotBlank();
        assertThat(first.alertId()).isNull();
        assertThat(first.count()).isEqualTo(1L);

        Map<Object, Object> hash = redisTemplate.opsForHash().entries(stateKey);
        assertThat(hash)
            .containsEntry("state", "PENDING")
            .containsEntry("token", first.leaseToken())
            .containsEntry("count", "1");
        Long initialTtlMs = redisTemplate.getExpire(stateKey, TimeUnit.MILLISECONDS);
        assertThat(initialTtlMs).isBetween(1_000L, 15_000L);

        AlertSuppressionResult second = service.suppress(fingerprint);
        assertThat(second.decision()).isEqualTo(AlertDecision.PENDING);
        assertThat(second.leaseToken()).isNull();
        assertThat(second.alertId()).isNull();
        // PENDING 期间不递增计数、不篡改 token、不续期。
        assertThat(redisTemplate.opsForHash().get(stateKey, "count")).isEqualTo("1");
        assertThat(redisTemplate.opsForHash().get(stateKey, "token")).isEqualTo(first.leaseToken());
        assertThat(redisTemplate.getExpire(stateKey, TimeUnit.MILLISECONDS)).isLessThanOrEqualTo(initialTtlMs);
    }

    @Test
    void confirm_validates_token_switches_to_confirmed_with_long_ttl_and_duplicate_hits_do_not_renew_ttl() throws Exception {
        AlertSuppressionServiceImpl service = createService(10, Duration.ofSeconds(15), Duration.ofMinutes(5));
        AlertFingerprint fingerprint = fingerprintFor("checkout", "ConfirmedFlow");
        String stateKey = service.stateKey(fingerprint);

        AlertSuppressionResult acquired = service.suppress(fingerprint);
        assertThat(service.confirm(fingerprint, "wrong-token", 99L)).isFalse();
        assertThat(redisTemplate.opsForHash().get(stateKey, "state")).isEqualTo("PENDING");
        assertThat(redisTemplate.opsForHash().get(stateKey, "alertId")).isNull();

        assertThat(service.confirm(fingerprint, acquired.leaseToken(), 42L)).isTrue();
        assertThat(redisTemplate.opsForHash().get(stateKey, "state")).isEqualTo("CONFIRMED");
        assertThat(redisTemplate.opsForHash().get(stateKey, "alertId")).isEqualTo("42");
        Long confirmedTtlMs = redisTemplate.getExpire(stateKey, TimeUnit.MILLISECONDS);
        assertThat(confirmedTtlMs).isGreaterThan(15_000L).isLessThanOrEqualTo(300_000L);

        // 重复确认必须是幂等 no-op，不能覆盖 alertId 或续期。
        assertThat(service.confirm(fingerprint, acquired.leaseToken(), 77L)).isFalse();
        assertThat(redisTemplate.opsForHash().get(stateKey, "alertId")).isEqualTo("42");

        Thread.sleep(60);
        AlertSuppressionResult duplicate1 = service.suppress(fingerprint);
        AlertSuppressionResult duplicate2 = service.suppress(fingerprint);
        assertThat(duplicate1.decision()).isEqualTo(AlertDecision.DUPLICATE);
        assertThat(duplicate1.alertId()).isEqualTo(42L);
        assertThat(duplicate1.count()).isEqualTo(2L);
        assertThat(duplicate2.decision()).isEqualTo(AlertDecision.DUPLICATE);
        assertThat(duplicate2.alertId()).isEqualTo(42L);
        assertThat(duplicate2.count()).isEqualTo(3L);
        // 命中 CONFIRMED 不得续期 5 分钟窗口。
        assertThat(redisTemplate.getExpire(stateKey, TimeUnit.MILLISECONDS)).isLessThan(confirmedTtlMs);
    }

    @Test
    void rollback_deletes_only_matching_pending_token_and_never_deletes_other_pending_or_confirmed() {
        AlertSuppressionServiceImpl service = createService(10, Duration.ofSeconds(15), Duration.ofMinutes(5));
        AlertFingerprint fpPending = fingerprintFor("payment", "RollbackPending");
        AlertFingerprint fpConfirmed = fingerprintFor("payment", "RollbackConfirmed");

        AlertSuppressionResult acquiredA = service.suppress(fpPending);
        assertThat(service.rollback(fpPending, "stale-token")).isFalse();
        assertThat(redisTemplate.hasKey(service.stateKey(fpPending))).isTrue();

        assertThat(service.rollback(fpPending, acquiredA.leaseToken())).isTrue();
        assertThat(redisTemplate.hasKey(service.stateKey(fpPending))).isFalse();

        // 清理后下一次请求可立即重新获得写库资格。
        AlertSuppressionResult reacquired = service.suppress(fpPending);
        assertThat(reacquired.decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(reacquired.leaseToken()).isNotEqualTo(acquiredA.leaseToken());

        // 已确认缓存绝不能被 rollback 删除。
        AlertSuppressionResult confirmedOwner = service.suppress(fpConfirmed);
        assertThat(service.confirm(fpConfirmed, confirmedOwner.leaseToken(), 88L)).isTrue();
        assertThat(service.rollback(fpConfirmed, confirmedOwner.leaseToken())).isFalse();
        assertThat(service.suppress(fpConfirmed).decision()).isEqualTo(AlertDecision.DUPLICATE);
    }

    @Test
    void expired_pending_lease_allows_takeover_and_blocks_stale_token_confirm_and_rollback() throws Exception {
        AlertSuppressionServiceImpl service = createService(10, Duration.ofMillis(250), Duration.ofSeconds(30));
        AlertFingerprint fingerprint = fingerprintFor("order", "LeaseTakeover");

        AlertSuppressionResult holderA = service.suppress(fingerprint);
        assertThat(holderA.decision()).isEqualTo(AlertDecision.ACCEPTED);

        Thread.sleep(350);

        AlertSuppressionResult holderB = service.suppress(fingerprint);
        assertThat(holderB.decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(holderB.leaseToken()).isNotEqualTo(holderA.leaseToken());

        // 慢请求 A 恢复后，旧 token 既不能覆盖也不能删除 B 建立的状态。
        assertThat(service.confirm(fingerprint, holderA.leaseToken(), 999L)).isFalse();
        assertThat(service.rollback(fingerprint, holderA.leaseToken())).isFalse();

        // B 仍可正常确认，后续请求拿到 B 确认的 alertId。
        assertThat(service.confirm(fingerprint, holderB.leaseToken(), 42L)).isTrue();
        AlertSuppressionResult hit = service.suppress(fingerprint);
        assertThat(hit.decision()).isEqualTo(AlertDecision.DUPLICATE);
        assertThat(hit.alertId()).isEqualTo(42L);
    }

    @Test
    void expired_confirmed_window_reopens_accepted_path_for_cache_rebuild() throws Exception {
        AlertSuppressionServiceImpl service = createService(10, Duration.ofSeconds(5), Duration.ofMillis(250));
        AlertFingerprint fingerprint = fingerprintFor("inventory", "ConfirmedExpiry");

        AlertSuppressionResult first = service.suppress(fingerprint);
        assertThat(service.confirm(fingerprint, first.leaseToken(), 42L)).isTrue();
        assertThat(service.suppress(fingerprint).decision()).isEqualTo(AlertDecision.DUPLICATE);

        Thread.sleep(350);

        AlertSuppressionResult rebuilt = service.suppress(fingerprint);
        assertThat(rebuilt.decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(rebuilt.leaseToken()).isNotEqualTo(first.leaseToken());
    }

    @Test
    void rejects_requests_above_global_per_second_limit_without_creating_state_hash() {
        AlertSuppressionServiceImpl service = createService(2, Duration.ofSeconds(15), Duration.ofMinutes(5));
        AlertFingerprint fp1 = fingerprintFor("checkout", "HighLatency");
        AlertFingerprint fp2 = fingerprintFor("payment", "HighErrorRate");
        AlertFingerprint fp3 = fingerprintFor("catalog", "HighCpu");

        assertThat(service.suppress(fp1).decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(service.suppress(fp2).decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(service.suppress(fp3).decision()).isEqualTo(AlertDecision.RATE_LIMITED);
        assertThat(redisTemplate.hasKey(service.stateKey(fp3))).isFalse();
    }

    @Test
    void v2_hash_key_coexists_with_legacy_string_key_without_wrongtype_error() {
        AlertSuppressionServiceImpl service = createService(10, Duration.ofSeconds(15), Duration.ofMinutes(5));
        AlertFingerprint fingerprint = fingerprintFor("legacy", "SmoothMigration");
        String legacyStringKey = "opspilot:alerts:fingerprint:" + fingerprint.value();
        testKeys.add(legacyStringKey);
        redisTemplate.opsForValue().set(legacyStringKey, "7", Duration.ofMinutes(1));

        AlertSuppressionResult acquired = service.suppress(fingerprint);
        assertThat(acquired.decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(service.confirm(fingerprint, acquired.leaseToken(), 55L)).isTrue();
        assertThat(service.suppress(fingerprint).alertId()).isEqualTo(55L);
    }

    @Test
    void recovers_cleanly_from_corrupted_confirmed_hash_missing_or_invalid_alert_id() {
        AlertSuppressionServiceImpl service = createService(10, Duration.ofSeconds(15), Duration.ofMinutes(5));
        AlertFingerprint missingIdFp = fingerprintFor("corrupt", "MissingAlertId");
        String missingKey = service.stateKey(missingIdFp);
        redisTemplate.opsForHash().put(missingKey, "state", "CONFIRMED");
        redisTemplate.expire(missingKey, Duration.ofSeconds(30));

        AlertSuppressionResult recoveredMissing = service.suppress(missingIdFp);
        assertThat(recoveredMissing.decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(recoveredMissing.leaseToken()).isNotBlank();
        assertThat(redisTemplate.opsForHash().get(missingKey, "state")).isEqualTo("PENDING");

        AlertFingerprint badIdFp = fingerprintFor("corrupt", "NonNumericAlertId");
        String badKey = service.stateKey(badIdFp);
        redisTemplate.opsForHash().putAll(badKey, Map.of("state", "CONFIRMED", "alertId", "not-a-number"));
        redisTemplate.expire(badKey, Duration.ofSeconds(30));

        AlertSuppressionResult recoveredBad = service.suppress(badIdFp);
        assertThat(recoveredBad.decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(recoveredBad.leaseToken()).isNotBlank();
        assertThat(redisTemplate.opsForHash().get(badKey, "state")).isEqualTo("PENDING");
    }

    @Test
    void concurrent_requests_for_same_fingerprint_grant_exactly_one_pending_lease() throws Exception {
        int concurrency = 16;
        AlertSuppressionServiceImpl service = createService(100, Duration.ofSeconds(15), Duration.ofMinutes(5));
        AlertFingerprint fingerprint = fingerprintFor("concurrency", "LuaAtomicity");

        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<AlertSuppressionResult>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(concurrency)) {
            for (int i = 0; i < concurrency; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    return service.suppress(fingerprint);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<AlertSuppressionResult> results = new ArrayList<>();
            for (Future<AlertSuppressionResult> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }

            long acceptedCount = results.stream().filter(r -> r.decision() == AlertDecision.ACCEPTED).count();
            long pendingCount = results.stream().filter(r -> r.decision() == AlertDecision.PENDING).count();
            assertThat(acceptedCount).isEqualTo(1L);
            assertThat(pendingCount).isEqualTo(concurrency - 1L);
        }
    }

    private AlertSuppressionServiceImpl createService(
        int requestsPerSecondLimit,
        Duration pendingLease,
        Duration confirmedTtl
    ) {
        AtomicInteger sequence = new AtomicInteger();
        AlertSuppressionProperties properties = new AlertSuppressionProperties(
            requestsPerSecondLimit,
            pendingLease,
            confirmedTtl,
            rateKeyPrefix,
            stateKeyPrefix,
            statsKeyPrefix
        );
        return new AlertSuppressionServiceImpl(
            redisTemplate,
            properties,
            Clock.fixed(FIXED_TIME, ZoneOffset.UTC),
            () -> "token-" + sequence.incrementAndGet()
        );
    }

    private AlertFingerprint fingerprintFor(String service, String rule) {
        AlertFingerprint fingerprint = AlertFingerprint.from(IncomingAlert.sample(
            service + "-" + testRunId,
            "prod",
            rule,
            Map.of("zone", "cn-a")
        ));
        testKeys.add(stateKeyPrefix + fingerprint.value());
        return fingerprint;
    }

    private RedisStandaloneConfiguration nativeRedisConfiguration() throws IOException {
        Properties properties = new Properties();
        Path envFile = Path.of(".env");
        if (Files.exists(envFile)) {
            try (InputStream input = Files.newInputStream(envFile)) {
                properties.load(input);
            }
        }
        String password = System.getenv("OPSPILOT_REDIS_PASSWORD");
        if (password == null || password.isBlank()) {
            password = properties.getProperty("OPSPILOT_REDIS_PASSWORD");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("原生 Redis 测试需要在 .env 配置 OPSPILOT_REDIS_PASSWORD");
        }
        RedisStandaloneConfiguration configuration = new RedisStandaloneConfiguration("192.168.25.129", 6379);
        configuration.setPassword(RedisPassword.of(password));
        return configuration;
    }
}
